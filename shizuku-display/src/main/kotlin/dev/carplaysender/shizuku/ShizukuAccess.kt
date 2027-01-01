package dev.carplaysender.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

sealed interface ShizukuState {
    /** Shizuku manager app is not installed and no Shizuku/Sui binder is active. */
    data object NotInstalled : ShizukuState
    /** Installed, but not started since the last reboot (or stopped). */
    data object NotRunning : ShizukuState
    data object NeedsPermission : ShizukuState
    data object Denied : ShizukuState
    data object Connecting : ShizukuState
    class Ready(val service: ICarDisplayService) : ShizukuState
}

/**
 * Tracks Shizuku and keeps this app's privileged service bound while it has users. Share one
 * instance per process: Shizuku runs one service for the whole app. Main thread only.
 */
class ShizukuAccess(private val context: Context, private val debuggable: Boolean) {
    private val _state = MutableStateFlow<ShizukuState>(notRunningState())
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val service = Shizuku.UserServiceArgs(ComponentName(context.packageName, CarDisplayService::class.java.name))
        .daemon(false) // it must not outlive the app and leave a display behind
        .processNameSuffix("cardisplay")
        .debuggable(debuggable)
        .version(10)

    private var users = 0
    private var binding = false
    private val main = Handler(Looper.getMainLooper())
    private var retryMs = FIRST_RETRY_MS

    /** Shizuku stays silent about a service that dies before it connects, so ask again after a while. */
    private val retry = Runnable {
        if (users == 0 || _state.value != ShizukuState.Connecting) return@Runnable
        binding = false
        if (Shizuku.pingBinder() && granted()) unbind()
        retryMs = (retryMs * 2).coerceAtMost(LONGEST_RETRY_MS)
        refresh()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            binding = false
            if (users == 0) return
            main.removeCallbacks(retry)
            retryMs = FIRST_RETRY_MS
            if (binder?.pingBinder() == true) {
                _state.value = ShizukuState.Ready(ICarDisplayService.Stub.asInterface(binder))
            } else {
                _state.value = notRunningState()
                main.post(::refresh)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            binding = false
            if (users == 0) return
            _state.value = if (Shizuku.pingBinder()) ShizukuState.Connecting else notRunningState()
            // Shizuku discards its record of this connection after the callback, and with it any new bind made here.
            main.post(::refresh)
        }
    }

    private val received = Shizuku.OnBinderReceivedListener { refresh() }
    private val died = Shizuku.OnBinderDeadListener {
        binding = false
        main.removeCallbacks(retry)
        _state.value = notRunningState()
    }
    private val answered = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) refresh() else _state.value = ShizukuState.Denied
    }

    /** Pair every call with one to [close]. */
    fun open() {
        if (++users > 1) return
        Shizuku.addBinderDeadListener(died)
        Shizuku.addRequestPermissionResultListener(answered)
        Shizuku.addBinderReceivedListenerSticky(received)
        refresh()
    }

    fun close() {
        if (users == 0 || --users > 0) return
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(died)
        Shizuku.removeRequestPermissionResultListener(answered)
        main.removeCallbacks(retry)
        binding = false
        retryMs = FIRST_RETRY_MS
        if (Shizuku.pingBinder() && granted()) unbind()
        _state.value = notRunningState()
    }

    private fun unbind() {
        runCatching { Shizuku.unbindUserService(service, connection, true) } // stops the process
        runCatching { Shizuku.unbindUserService(service, connection, false) } // forgets the connection
    }

    /** Shows Shizuku's own prompt, or connects immediately if already granted. */
    fun requestPermission() {
        if (!Shizuku.pingBinder()) {
            _state.value = notRunningState()
            return
        }
        if (granted()) {
            refresh()
        } else {
            Shizuku.requestPermission(0)
        }
    }

    /**
     * Re-evaluates Shizuku status (e.g. when returning from the Shizuku app after starting it
     * or granting permission in Authorized applications, or before starting a CarPlay session).
     */
    fun recheck() {
        if (users == 0) return
        val current = _state.value
        if (current is ShizukuState.Ready) {
            if (Shizuku.pingBinder() && runCatching { current.service.asBinder().pingBinder() }.getOrDefault(false)) {
                return
            }
            binding = false
            refresh()
            return
        }
        if (!Shizuku.pingBinder()) {
            binding = false
            main.removeCallbacks(retry)
            _state.value = notRunningState()
            return
        }
        if (granted()) {
            if (!binding) refresh()
        } else if (current != ShizukuState.Denied) {
            _state.value = ShizukuState.NeedsPermission
        }
    }

    fun isShizukuAppInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun notRunningState(): ShizukuState =
        if (isShizukuAppInstalled()) ShizukuState.NotRunning else ShizukuState.NotInstalled

    private fun refresh() {
        if (users == 0) return
        if (!Shizuku.pingBinder()) {
            binding = false
            main.removeCallbacks(retry)
            _state.value = notRunningState()
            return
        }
        if (!granted()) {
            binding = false
            main.removeCallbacks(retry)
            _state.value = ShizukuState.NeedsPermission
            return
        }
        val current = _state.value
        if (current is ShizukuState.Ready && runCatching { current.service.asBinder().pingBinder() }.getOrDefault(false)) {
            return
        }
        if (binding) return
        binding = true
        _state.value = ShizukuState.Connecting
        Shizuku.bindUserService(service, connection)
        main.removeCallbacks(retry)
        main.postDelayed(retry, retryMs)
    }

    private fun granted() = runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_DOWNLOAD_URL = "https://shizuku.rikka.app/"
        private const val FIRST_RETRY_MS = 5_000L
        private const val LONGEST_RETRY_MS = 60_000L
    }
}
