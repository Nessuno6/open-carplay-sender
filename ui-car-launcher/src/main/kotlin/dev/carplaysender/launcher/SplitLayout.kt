package dev.carplaysender.launcher

import android.graphics.Rect
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

/** Where two apps and the handle between them go. Side by side, or stacked on a tall screen. */
data class SplitLayout(val first: Rect, val handle: Rect, val second: Rect)

/**
 * Home page with a live map: its card on the left, brief and music [widgets] on the right.
 * The card consists of three windows, [top], [map] and [bar]; see MapFrame.kt. The outer two also
 * cover the margin above and below the card, which would be black without a window.
 */
data class HomeMapLayout(val card: Rect, val top: Rect, val map: Rect, val bar: Rect, val widgets: Rect)

/** What letting go of the handle means. */
sealed interface SplitChoice {
    data class Resize(val fraction: Float) : SplitChoice
    data object OnlyFirst : SplitChoice
    data object OnlySecond : SplitChoice
}

val CarLayout.stacked: Boolean get() = content.height() > content.width()

/** Divides [content] for the home page. Null on tall screens, where a card with shortcuts replaces the live map. */
fun CarLayout.homeMapSplit(): HomeMapLayout? {
    if (stacked) return null
    fun px(size: Dp) = (size.value * densityDpi / 160).roundToInt()
    val margin = px(CarDimens.Margin)
    val width = (content.width() - margin * 2) * 61 / 100
    val card = Rect(content.left, content.top + margin, content.left + width, content.bottom - margin)
    val mapTop = card.top + px(CarDimens.MapTop)
    val mapBottom = card.bottom - px(CarDimens.MapBar)
    return HomeMapLayout(
        card = card,
        top = Rect(card.left, content.top, card.right, mapTop),
        map = Rect(card.left, mapTop, card.right, mapBottom),
        bar = Rect(card.left, mapBottom, card.right, content.bottom),
        widgets = Rect(card.right, content.top, content.right, content.bottom)
    )
}

/** Where a new message goes: in the middle of the content's top edge. */
fun CarLayout.messageAlert(): Rect {
    fun px(dp: Int) = dp * densityDpi / 160
    val width = minOf(content.width() - px(28), px(620))
    val left = content.left + (content.width() - width) / 2
    val top = content.top + px(14)
    return Rect(left, top, left + width, minOf(top + px(140), content.bottom))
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
