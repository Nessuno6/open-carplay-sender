package dev.carplaysender.shizuku

import android.graphics.Bitmap
import android.graphics.Rect
import android.media.session.MediaSession
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Surface
import dev.carplaysender.display.HidKeyTranslator
import dev.carplaysender.display.HidTouchTranslator
import dev.carplaysender.display.LetterWheel
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.api.DisplaySource
import dev.carplaysender.protocol.hid.HidInputEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Counts of input events the system accepted and refused. */
data class InjectionStats(val accepted: Long = 0, val refused: Long = 0)

/**
 * Runs real Android apps on a virtual display that draws into [surface]: an encoder's input
 * surface for the car, or a view for the on-phone preview.
 */
class ShizukuDisplaySource(
    private val service: ICarDisplayService,
    private val surface: Surface?,
    private val onStats: (InjectionStats) -> Unit = {}
) : DisplaySource {
    override val sourceId = "shizuku"

    private sealed interface Input {
        class Hid(val event: HidInputEvent) : Input
        data object CancelTouch : Input
        class Text(val text: String) : Input
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** One queue and one consumer: gestures only make sense in order. */
    private val input = Channel<Input>(Channel.UNLIMITED)
    private var displayId = NO_DISPLAY

    override suspend fun start(config: DisplayConfig) {
        try {
            withContext(Dispatchers.IO) {
                displayId = service.createDisplay("CarPlay", config.widthPixels, config.heightPixels, config.densityDpi, surface)
            }
        } catch (e: CancellationException) {
            stop() // the display may have been created anyway
            throw e
        }
        scope.launch { inject(HidTouchTranslator(config.widthPixels, config.heightPixels), HidKeyTranslator()) }
    }

    private suspend fun inject(touch: HidTouchTranslator, keys: HidKeyTranslator) {
        var stats = InjectionStats()
        fun count(accepted: Boolean) {
            stats = if (accepted) stats.copy(accepted = stats.accepted + 1) else stats.copy(refused = stats.refused + 1)
        }
        for (item in input) {
            try {
                when (item) {
                    is Input.Text -> typed(item.text).forEach { count(service.injectKey(displayId, it)) }
                    Input.CancelTouch -> touch.cancel { count(service.injectMotion(displayId, it)) }
                    is Input.Hid -> {
                        val event = item.event
                        if (event is HidInputEvent.MultiTouch) touch.translate(event.points) { count(service.injectMotion(displayId, it)) }
                        keys.translate(event).forEach { count(service.injectKey(displayId, it)) }
                    }
                }
            } catch (e: RemoteException) {
                Log.w(TAG, "The Shizuku service is gone", e)
                return
            } catch (e: IllegalStateException) { // reported by the service
                Log.w(TAG, "Input was not injected", e)
                count(false)
            }
            onStats(stats)
        }
    }

    /**
     * Starts an app on the car display, full screen or in a window at [bounds] (display pixels).
     * Returns false if Android refused.
     */
    suspend fun launch(packageName: String, className: String, bounds: Rect? = null): Boolean =
        withContext(Dispatchers.IO) { service.launch(displayId, packageName, className, null, bounds) >= 0 }

    /** Asks an app to show [uri], in a window at [bounds]. */
    suspend fun view(packageName: String, uri: String, bounds: Rect): Boolean =
        withContext(Dispatchers.IO) { service.launch(displayId, packageName, null, uri, bounds) >= 0 }

    /** Open windows, topmost first; the first one has focus. */
    suspend fun windows(): List<CarWindow> = withContext(Dispatchers.IO) { service.windows(displayId) }

    /** Whether a window that was on the car display is on the phone's own screen now. */
    suspend fun isOnPhone(taskId: Int): Boolean = withContext(Dispatchers.IO) { service.isOnPhone(taskId) }

    suspend fun setCorners(corners: IntArray, radius: Int, color: Int, card: Rect?, frameWidth: Int) =
        withContext(Dispatchers.IO) { service.setCorners(displayId, corners, radius, color, card, frameWidth) }

    /** Covers the apps in [area] with a card for each of [panes] until [uncover]. Null [icons] keep the ones of before. */
    suspend fun cover(area: Rect, panes: List<Rect>, icons: List<Bitmap>?, cardColor: Int) =
        withContext(Dispatchers.IO) { service.cover(displayId, area, panes.toTypedArray(), icons, cardColor) }

    suspend fun glow(light: Int) = withContext(Dispatchers.IO) { service.glow(displayId, light) }

    suspend fun isListening(packageName: String): Boolean = withContext(Dispatchers.IO) { service.isListening(packageName) }

    suspend fun uncover() = withContext(Dispatchers.IO) { service.uncover(displayId) }

    /** Moves and resizes several windows in one step. */
    suspend fun arrange(windows: Map<CarWindow, Rect>) =
        withContext(Dispatchers.IO) { service.arrange(displayId, windows.keys.map { it.taskId }.toIntArray(), windows.values.toTypedArray()) }

    suspend fun fillPhone(taskId: Int) = withContext(Dispatchers.IO) { service.fillPhone(taskId) }

    suspend fun focus(window: CarWindow): Boolean = withContext(Dispatchers.IO) { service.focus(displayId, window.taskId) }

    /** Moves or resizes an open app without disturbing it. False if it is not open. */
    suspend fun resize(window: CarWindow, bounds: Rect): Boolean =
        withContext(Dispatchers.IO) { service.resize(displayId, window.taskId, bounds) }

    /** Atomically raises a window above all other tasks on the car display and resizes it. */
    suspend fun raiseAndResize(window: CarWindow, bounds: Rect): Boolean =
        withContext(Dispatchers.IO) { service.raiseAndResize(displayId, window.taskId, bounds) }

    /** @param action what to ask [className] for; empty for the phone's own assistant */
    suspend fun startAssistant(packageName: String, className: String, action: String, listener: String, bounds: Rect, screenshot: Boolean): Boolean =
        withContext(Dispatchers.IO) { service.startAssistant(displayId, packageName, className, action, listener, bounds, screenshot) }

    suspend fun mediaSession(): MediaSession.Token? = withContext(Dispatchers.IO) { service.mediaSession() }

    suspend fun setSurface(surface: Surface?) = withContext(Dispatchers.IO) { service.setSurface(displayId, surface) }

    override fun onHidEvent(event: HidInputEvent) {
        input.trySend(Input.Hid(event))
    }

    /** Types into the text field that has the cursor, after all input before it. */
    fun type(text: String) {
        input.trySend(Input.Text(text))
    }

    /** Only while the keyboard is open; otherwise this is the Back key. Android opens it again if it is closed any other way. */
    fun closeKeyboard() = type(CLOSE_KEYBOARD)

    private val keyboard by lazy { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD) }

    private fun typed(text: String): List<KeyEvent> = when (text) {
        LetterWheel.DONE -> pressed(KeyEvent.KEYCODE_ENTER)
        LetterWheel.DELETE -> pressed(KeyEvent.KEYCODE_DEL)
        CLOSE_KEYBOARD -> pressed(KeyEvent.KEYCODE_BACK)
        else -> keyboard.getEvents(text.toCharArray())?.toList().orEmpty()
    }

    private fun pressed(code: Int): List<KeyEvent> {
        val time = SystemClock.uptimeMillis()
        return listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map {
            KeyEvent(time, time, it, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        }
    }

    /** Whether a text field has the cursor; one of the FIELD constants of the service. */
    suspend fun textField(): Int = withContext(Dispatchers.IO) { service.textField(displayId) }

    /** Whether text fields open the keyboard on the phone instead of the car display. */
    suspend fun setKeyboardOnPhone(onPhone: Boolean) = withContext(Dispatchers.IO) { service.setKeyboardOnPhone(displayId, onPhone) }

    suspend fun showWheel(area: Rect, picture: Bitmap) = withContext(Dispatchers.IO) { service.showWheel(displayId, area, picture) }

    suspend fun hideWheel() = withContext(Dispatchers.IO) { service.hideWheel(displayId) }

    /** Ends the current touch without the click or fling that lifting the finger would cause. */
    fun cancelTouch() {
        input.trySend(Input.CancelTouch)
    }

    /** Apps redraw on their own; nothing to force. */
    override fun requestRefresh() = Unit

    /** Always completes, even when the caller was cancelled: apps must not keep running unseen. */
    override suspend fun stop() = withContext<Unit>(NonCancellable + Dispatchers.IO) {
        input.close()
        scope.coroutineContext.job.cancelAndJoin()
        try {
            service.releaseDisplay(displayId)
        } catch (e: RemoteException) {
            Log.i(TAG, "Display already gone with its service")
        }
    }

    companion object {
        private const val TAG = "ShizukuDisplaySource"
        private const val NO_DISPLAY = -1
        private const val CLOSE_KEYBOARD = "\u001B"

        /**
         * Density for a head unit [heightPixels] tall. [baseDpi] (160 to 240) is what suits a
         * 720-pixel-tall screen; it scales with height so apps keep the same size on sharper ones.
         */
        fun densityFor(heightPixels: Int, baseDpi: Int = 200): Int = (baseDpi * heightPixels / 720).coerceIn(120, 640)
    }
}
