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
    /** Not installed, or installed but not started since the last reboot. */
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
    private val _state = MutableStateFlow<ShizukuState>(ShizukuState.NotRunning)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val service = Shizuku.UserServiceArgs(ComponentName(context.packageName, CarDisplayService::class.java.name))
        .daemon(false) // it must not outlive the app and leave a display behind
        .processNameSuffix("cardisplay")
        .debuggable(debuggable)
        .version(3)

    private var users = 0
    private val main = Handler(Looper.getMainLooper())
    private var retryMs = FIRST_RETRY_MS

    /** Shizuku stays silent about a service that dies before it connects, so ask again after a while. */
    private val retry = Runnable {
        if (users == 0 || _state.value != ShizukuState.Connecting) return@Runnable
        if (Shizuku.pingBinder() && granted()) unbind()
        retryMs = (retryMs * 2).coerceAtMost(LONGEST_RETRY_MS)
        refresh()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            if (users == 0) return
            main.removeCallbacks(retry)
            retryMs = FIRST_RETRY_MS
            _state.value = if (binder?.pingBinder() == true) ShizukuState.Ready(ICarDisplayService.Stub.asInterface(binder)) else ShizukuState.NotRunning
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (users == 0) return
            _state.value = ShizukuState.Connecting
            // Shizuku discards its record of this connection after the callback, and with it any new bind made here.
            main.post(::refresh)
        }
    }

    private val received = Shizuku.OnBinderReceivedListener { refresh() }
    private val died = Shizuku.OnBinderDeadListener { _state.value = ShizukuState.NotRunning }
    private val answered = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) refresh() else _state.value = ShizukuState.Denied
    }

    /** Pair every call with one to [close]. */
    fun open() {
        if (++users > 1) return
        Shizuku.addBinderDeadListener(died)
        Shizuku.addRequestPermissionResultListener(answered)
        Shizuku.addBinderReceivedListenerSticky(received)
    }

    fun close() {
        if (--users > 0) return
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(died)
        Shizuku.removeRequestPermissionResultListener(answered)
        main.removeCallbacks(retry)
        retryMs = FIRST_RETRY_MS
        if (Shizuku.pingBinder() && granted()) unbind()
        _state.value = ShizukuState.NotRunning
    }

    private fun unbind() {
        Shizuku.unbindUserService(service, connection, true) // stops the process
        Shizuku.unbindUserService(service, connection, false) // forgets the connection
    }

    /** Shows Shizuku's own prompt. */
    fun requestPermission() {
        if (Shizuku.pingBinder()) Shizuku.requestPermission(0)
    }

    /** Notices access that was granted in the Shizuku app rather than through its prompt. */
    fun recheck() {
        if (_state.value == ShizukuState.Denied || _state.value == ShizukuState.NeedsPermission) {
            if (Shizuku.pingBinder() && granted()) refresh()
        }
    }

    private fun refresh() {
        when {
            users == 0 -> Unit
            !Shizuku.pingBinder() -> _state.value = ShizukuState.NotRunning
            !granted() -> _state.value = ShizukuState.NeedsPermission
            else -> {
                _state.value = ShizukuState.Connecting
                Shizuku.bindUserService(service, connection)
                main.removeCallbacks(retry)
                main.postDelayed(retry, retryMs)
            }
        }
    }

    private fun granted() = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val FIRST_RETRY_MS = 5_000L
        const val LONGEST_RETRY_MS = 60_000L
    }
}
