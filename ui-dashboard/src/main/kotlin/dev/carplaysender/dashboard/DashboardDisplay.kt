package dev.carplaysender.dashboard

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.view.Surface
import android.view.ViewGroup.LayoutParams
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.carplaysender.dashboard.style.AppStyle
import dev.carplaysender.display.HidKeyTranslator
import dev.carplaysender.display.HidTouchTranslator
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.api.DisplaySource
import dev.carplaysender.protocol.hid.HidInputEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Renders the Compose dashboard on a private virtual display that draws into [surface], and feeds
 * the head unit's touches and keys back into it.
 *
 * @param pictureWidth size of [surface]'s buffers, which can be smaller than the head unit's
 *   display; density is scaled with it so the layout stays the same.
 */
class DashboardDisplay(
    private val context: Context,
    private val surface: Surface,
    private val pictureWidth: Int,
    private val pictureHeight: Int,
    private val receiverName: String,
    private val night: Boolean,
    private val style: AppStyle
) : DisplaySource {
    override val sourceId = "dashboard"

    private val main = MainScope()
    private var display: VirtualDisplay? = null
    private var window: DashboardWindow? = null
    private val touch = HidTouchTranslator(pictureWidth, pictureHeight)
    private val keyTranslator = HidKeyTranslator()

    override suspend fun start(config: DisplayConfig) = withContext(Dispatchers.Main) {
        val density = config.densityDpi * pictureWidth / config.widthPixels
        val virtual = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
            "CarPlay dashboard", pictureWidth, pictureHeight, density, surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
        )
        display = virtual
        val state = DashboardState(receiverName, "${config.widthPixels} × ${config.heightPixels}, up to ${config.maxFps} fps", night, style)
        window = DashboardWindow(context, virtual.display, state).also { it.show() }
    }

    override fun onHidEvent(event: HidInputEvent) {
        main.launch { window?.let { handle(it, event) } }
    }

    fun setNight(night: Boolean) {
        main.launch { window?.state?.night = night }
    }

    override fun requestRefresh() {
        main.launch { window?.window?.decorView?.invalidate() }
    }

    override suspend fun stop() = withContext(Dispatchers.Main) {
        window?.dismiss()
        window = null
        display?.release()
        display = null
        main.cancel()
    }

    private fun handle(window: DashboardWindow, event: HidInputEvent) {
        if (event is HidInputEvent.MultiTouch) {
            touch.translate(event.points, window::dispatchTouchEvent)
            return
        }
        describe(event)?.let { window.state.lastInput = it }
        val keys = keyTranslator.translate(event)
        if (keys.isNotEmpty()) window.state.leaveTouchMode()
        keys.forEach(window::dispatchKeyEvent)
    }

    private fun describe(event: HidInputEvent): String? = when (event) {
        is HidInputEvent.MultiTouch -> null
        is HidInputEvent.RotaryKnob -> if (event.delta > 0) "Knob turned right" else "Knob turned left"
        is HidInputEvent.Dpad -> when {
            event.up -> "Knob pushed up"
            event.down -> "Knob pushed down"
            event.left -> "Knob pushed left"
            event.right -> "Knob pushed right"
            else -> null
        }
        is HidInputEvent.Button ->
            if (event.pressed) event.key.name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase) + " key" else null
    }
}

private class DashboardWindow(context: Context, display: android.view.Display, val state: DashboardState) :
    Presentation(context, display), LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedState.performRestore(null)
        val window = checkNotNull(window)
        window.setLayout(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        window.setBackgroundDrawable(null)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.decorView.setPadding(0, 0, 0, 0)
        window.decorView.setViewTreeLifecycleOwner(this)
        window.decorView.setViewTreeSavedStateRegistryOwner(this)
        setContentView(ComposeView(context).apply { setContent { CarDashboard(state) } })
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onStop() {
        registry.currentState = Lifecycle.State.DESTROYED
        super.onStop()
    }
}
