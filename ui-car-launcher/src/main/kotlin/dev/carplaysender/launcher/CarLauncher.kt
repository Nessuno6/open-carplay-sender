package dev.carplaysender.launcher

import android.graphics.Rect
import dev.carplaysender.dashboard.style.AppStyle
import android.media.session.MediaController
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

data class CarApp(val label: String, val packageName: String, val className: String, val icon: ImageBitmap)

/** Moves or adds [packageName] to the front of a most-recent-first list. */
fun List<String>.withNewest(packageName: String): List<String> = (listOf(packageName) + this).distinct().take(6)

/** [ON_PHONE] stands in for an app that left the car screen for the phone. */
enum class CarPage { HOME, APPS, SETTINGS, PICK_FOR_SPLIT, ON_PHONE }

/**
 * Packages of the apps on screen; [first] is on the left, or on top on a tall screen. With a [third]
 * app, it and [second] share the other side, one above the other (next to each other on a tall screen).
 */
data class SplitApps(val first: String, val second: String, val third: String? = null) {
    val all: List<String> get() = listOfNotNull(first, second, third)
}

data class CarUiState(
    val dark: Boolean = true,
    val style: AppStyle = AppStyle.ONE_UI,
    val page: CarPage = CarPage.HOME,
    /** Packages of other apps visible on the car display, topmost first. */
    val visibleApps: List<String> = emptyList(),
    /** The most recently opened apps, newest first. */
    val recentApps: List<String> = emptyList(),
    val split: SplitApps? = null,
    /** Share of the content area given to [SplitApps.first] while split screen is active. */
    val splitFraction: Float = 0.5f,
    /** With three apps, the second one's part of what it shares with the third. */
    val sideFraction: Float = 0.5f,
    /** Two apps go above each other instead of side by side. */
    val stacked: Boolean = false,
    /** True while the real map app is placed live beside the home cards on [CarPage.HOME]. */
    val homeMapEmbedded: Boolean = false,
    /** Apps that were on the car screen and are open on the phone now, oldest first. Home brings them back. */
    val onPhone: List<String> = emptyList(),
    /** The phone's assistant; null if it has none that listens on request. */
    val assistant: String? = null,
    val media: MediaController? = null,
    /** The message on screen right now. */
    val message: CarMessage? = null,
    /** The phone call going on. */
    val call: CarCall? = null,
    /** The car's own screen; null if there is no car to go back to. */
    val car: CarScreenLink? = null
)

/** @param icon the picture the car sent for itself, if it did */
data class CarScreenLink(val label: String, val icon: ImageBitmap?)

/** What the launcher's windows can ask of whoever runs the car display. */
interface CarLauncherHost {
    val state: StateFlow<CarUiState>
    fun open(packageName: String)
    /** Puts [packageName] next to the app that is open now. */
    fun openBeside(packageName: String)
    /** Opens the apps of a combination together. */
    fun openCombo(combo: Combo)
    fun endSplit()
    /*
     * Three apps have two handles. For those below, side means the one between the second and the third.
     */

    /** Swaps the two split apps' sides while keeping each app's share of the screen. */
    fun swapSplit(side: Boolean)
    /** Lets the handle's window cover both apps while it shows its action pill. */
    fun expandHandle(active: Boolean, side: Boolean)
    /** Shows how the apps would be divided while the handle is dragged; null if the user gave up. */
    fun previewSplit(fraction: Float?, side: Boolean)
    /** The share of the first app if the handle were at this point of the display. */
    fun splitFractionAt(x: Float, y: Float, side: Boolean): Float
    fun resizeSplit(fraction: Float, side: Boolean)
    fun talkToAssistant()
    /** The Back key, for whatever is open. */
    fun back()
    /** Returns to the app that was open before. */
    fun openLast()
    fun show(page: CarPage)
    /** The Home key: brings back the apps that left for the phone; without any it shows the home page. */
    fun home()
    /** Reads the message on screen aloud. */
    fun readMessage()
    fun replyToMessage(text: String)
    /** Closes the message, and stops reading it. */
    fun dismissMessage()
    fun answerCall()
    /** Declines a call that rings, and hangs up any other. */
    fun endCall()
    fun muteCall()
    /** Brings the call's card back. */
    fun showCall()
    /** Leaves for the car's own screen. */
    fun showCar()
}

/**
 * Connects the launcher's activities to their host. Android creates the activities, so they cannot
 * be handed one directly; both live in this process.
 */
object CarLauncher {
    val host = MutableStateFlow<CarLauncherHost?>(null)

    /** Areas of a display of the given size, as Samsung Auto in DeX divides it. */
    fun layout(width: Int, height: Int, densityDpi: Int, taskbar: Boolean = true): CarLayout {
        val sidebar = maxOf(width * 13 / 100, 92 * densityDpi / 160).coerceAtMost(width / 3)
        val bottom = if (taskbar) height - (CarDimens.Taskbar.value * densityDpi / 160).roundToInt() else height
        return CarLayout(
            sidebar = Rect(0, 0, sidebar, height),
            content = Rect(sidebar, 0, width, bottom),
            taskbar = if (taskbar) Rect(sidebar, bottom, width, height) else null,
            densityDpi = densityDpi
        )
    }
}

/** [taskbar] is null if the user turned it off; the areas never overlap. */
data class CarLayout(val sidebar: Rect, val content: Rect, val taskbar: Rect?, val densityDpi: Int)
