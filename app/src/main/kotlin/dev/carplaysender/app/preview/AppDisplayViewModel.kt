package dev.carplaysender.app.preview

import android.app.Application
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.view.MotionEvent
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.carplaysender.app.AppsCarScreen
import dev.carplaysender.app.SenderApp
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.shizuku.InjectionStats
import dev.carplaysender.shizuku.ShizukuDisplaySource
import dev.carplaysender.shizuku.ShizukuState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PreviewUi(
    /** A car session needs the one display there is. */
    val carConnected: Boolean = false,
    val problem: String? = null,
    val stats: InjectionStats = InjectionStats()
)

/** Owns the previewed car screen for as long as the preview exists, across rotation and resizing. */
class AppDisplayViewModel(private val app: Application) : AndroidViewModel(app) {
    private val access = (app as SenderApp).shizuku
    private val preferences = CarPreferences.get(app)
    val shizuku: StateFlow<ShizukuState> = access.state
    val settings = preferences.settings
    private val _ui = MutableStateFlow(PreviewUi())
    val ui: StateFlow<PreviewUi> = _ui.asStateFlow()

    /**
     * Stands in while the preview is not on screen. Android turns a display without a surface off,
     * pausing its apps; in the car the encoder's surface is always there.
     */
    private val hidden = ImageReader.newInstance(WIDTH, HEIGHT, ImageFormat.PRIVATE, 2).apply {
        setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(app.mainLooper))
    }
    private val surface = MutableStateFlow<Surface?>(null)
    /** Serialises creating, moving and releasing the display. */
    private val mutex = Mutex()
    private var screen: AppsCarScreen? = null
    /** The service and the settings that need a new display: content size and taskbar. */
    private var appliedTo: Pair<ShizukuState.Ready, Pair<Int, Boolean>>? = null

    init {
        access.open()
        viewModelScope.launch {
            combine(shizuku, surface, settings, (app as SenderApp).controller.target) { state, surface, settings, target ->
                _ui.update { it.copy(carConnected = target != null) }
                Triple((state as? ShizukuState.Ready).takeIf { target == null }, surface, settings.baseDpi to settings.taskbar)
            }.distinctUntilChanged().collect { (ready, surface, look) -> mutex.withLock { apply(ready, surface, look) } }
        }
    }

    private suspend fun apply(ready: ShizukuState.Ready?, surface: Surface?, look: Pair<Int, Boolean>) = guarded {
        if (ready != null && appliedTo == ready to look) {
            screen?.setSurface(surface ?: hidden.surface)
            return@guarded
        }
        screen?.stop()
        screen = null
        appliedTo = null
        if (ready == null || surface == null) return@guarded
        val created = AppsCarScreen(app, ready.service, surface, { problem -> _ui.update { it.copy(problem = problem) } }) { stats -> _ui.update { it.copy(stats = stats) } }
        created.start(DisplayConfig("preview", WIDTH, HEIGHT, 0, 0, densityDpi = ShizukuDisplaySource.densityFor(HEIGHT, look.first)))
        screen = created
        appliedTo = ready to look
        _ui.update { it.copy(problem = null, stats = InjectionStats()) }
    }

    /** Access may have been granted in the Shizuku app meanwhile. */
    fun recheck() = access.recheck()

    fun requestPermission() = access.requestPermission()

    fun setSurface(value: Surface?) { surface.value = value }

    fun setBaseDpi(value: Int) = preferences.update { it.copy(baseDpi = value) }

    fun press(button: CarButton) {
        screen?.onHidEvent(HidInputEvent.Button(button, true))
        screen?.onHidEvent(HidInputEvent.Button(button, false))
    }

    fun turnKnob(delta: Int) { screen?.onHidEvent(HidInputEvent.RotaryKnob(delta)) }

    fun nudge(up: Boolean = false, down: Boolean = false, left: Boolean = false, right: Boolean = false) {
        screen?.onHidEvent(HidInputEvent.Dpad(up, down, left, right))
        screen?.onHidEvent(HidInputEvent.Dpad(up = false, down = false, left = false, right = false))
    }

    /** Sends a touch on the preview the way the car does: as normalized HID contacts. */
    fun touch(event: MotionEvent, width: Int, height: Int) {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            screen?.cancelTouch()
            return
        }
        val lifted = when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> event.actionIndex
            else -> -1
        }
        val points = List(event.pointerCount) { i ->
            HidInputEvent.TouchPoint(
                pointerId = event.getPointerId(i),
                isDown = i != lifted,
                xNorm = (event.getX(i) / width).coerceIn(0f, 1f),
                yNorm = (event.getY(i) / height).coerceIn(0f, 1f)
            )
        }
        screen?.onHidEvent(HidInputEvent.MultiTouch(points))
    }

    override fun onCleared() {
        // viewModelScope is already cancelled here, and the display must still be released.
        CoroutineScope(Dispatchers.Main + NonCancellable).launch {
            mutex.withLock { guarded { screen?.stop() } }
            access.close()
            hidden.close()
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: IllegalStateException) { // the service reports its failures this way
            _ui.update { it.copy(problem = e.message) }
        } catch (e: android.os.RemoteException) {
            _ui.update { it.copy(problem = "The Shizuku service stopped") }
        }
    }

    companion object {
        /** A common head-unit size; a car session uses the car's own. */
        const val WIDTH = 1280
        const val HEIGHT = 720
    }
}
