package dev.carplaysender.launcher

import android.graphics.Rect

/** Where two apps and the handle between them go. Side by side, or stacked on a tall screen. */
data class SplitLayout(val first: Rect, val handle: Rect, val second: Rect)

/** Non-overlapping home layout: live map app on the left, Brief + Music widgets on the right. */
data class HomeMapLayout(val map: Rect, val widgets: Rect)

/** What letting go of the handle means. */
sealed interface SplitChoice {
    data class Resize(val fraction: Float) : SplitChoice
    data object OnlyFirst : SplitChoice
    data object OnlySecond : SplitChoice
}

val CarLayout.stacked: Boolean get() = content.height() > content.width()

/**
 * Splits [content] into the live map pane (57%) and the home widgets pane (43%) on landscape
 * screens. Returns null on tall/portrait displays where the fallback card layout is used.
 */
fun CarLayout.homeMapSplit(): HomeMapLayout? {
    if (stacked) return null
    val mapWidth = (content.width() * 57 / 100)
    val splitX = content.left + mapWidth
    return HomeMapLayout(
        map = Rect(content.left, content.top, splitX, content.bottom),
        widgets = Rect(splitX, content.top, content.right, content.bottom)
    )
}

/** Divides the content area so that the first app gets [fraction] of it. */
fun CarLayout.split(fraction: Float, handleSize: Int): SplitLayout {
    val length = if (stacked) content.height() else content.width()
    val start = ((length - handleSize) * fraction).toInt()
    return if (stacked) {
        val top = content.top + start
        SplitLayout(
            Rect(content.left, content.top, content.right, top),
            Rect(content.left, top, content.right, top + handleSize),
            Rect(content.left, top + handleSize, content.right, content.bottom)
        )
    } else {
        val left = content.left + start
        SplitLayout(
            Rect(content.left, content.top, left, content.bottom),
            Rect(left, content.top, left + handleSize, content.bottom),
            Rect(left + handleSize, content.top, content.right, content.bottom)
        )
    }
}

/** Dragging close to an edge closes that app, like Samsung's split screen; the middle is easy to hit. */
fun splitChoice(fraction: Float): SplitChoice = when {
    fraction < CLOSE_AT -> SplitChoice.OnlySecond
    fraction > 1 - CLOSE_AT -> SplitChoice.OnlyFirst
    fraction in 0.46f..0.54f -> SplitChoice.Resize(0.5f)
    else -> SplitChoice.Resize(fraction.coerceIn(SMALLEST, 1 - SMALLEST))
}

private const val CLOSE_AT = 0.14f
private const val SMALLEST = 0.25f
