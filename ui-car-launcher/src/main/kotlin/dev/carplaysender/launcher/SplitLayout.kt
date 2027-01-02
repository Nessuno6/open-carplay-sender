package dev.carplaysender.launcher

import android.graphics.Rect
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

/** Where the apps and the handle between them go. Side by side, or stacked on a tall screen. [third] and the [sideHandle] before it are null for two apps. */
data class SplitLayout(val first: Rect, val handle: Rect, val second: Rect, val sideHandle: Rect? = null, val third: Rect? = null)

/** Windows of a split screen that lacks some apps, and the [free] place for a note about those. */
data class PartialSplit(val windows: Map<String, Rect>, val free: Rect)

/** Home page with a live map: its [map] on the left, brief and music [widgets] on the right. [top] and [bar] cover the margins of the map. */
data class HomeMapLayout(val top: Rect, val map: Rect, val bar: Rect, val widgets: Rect)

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
    val map = Rect(content.left, content.top + margin, content.left + width, content.bottom - margin)
    return HomeMapLayout(
        top = Rect(map.left, content.top, map.right, map.top),
        map = map,
        bar = Rect(map.left, map.bottom, map.right, content.bottom),
        widgets = Rect(map.right, content.top, content.right, content.bottom)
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

/** Where a phone call goes: in the middle of the content's top edge, narrower than a message, as it stays. */
fun CarLayout.call(): Rect {
    fun px(dp: Int) = dp * densityDpi / 160
    val width = minOf(content.width() - px(28), px(380))
    val left = content.left + (content.width() - width) / 2
    val top = content.top + px(14)
    return Rect(left, top, left + width, minOf(top + px(148), content.bottom))
}

/** Where the assistant goes: a card at the bottom right that leaves the map and music visible, with room for an answer. */
fun CarLayout.assistant(): Rect {
    fun px(dp: Int) = dp * densityDpi / 160
    val margin = px(CarDimens.AssistantFrame.value.toInt())
    val width = minOf(content.width() - margin * 2, px(440))
    val height = minOf(content.height() - margin * 2, px(320))
    return Rect(content.right - margin - width, content.bottom - margin - height, content.right - margin, content.bottom - margin)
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

/** As above, with the second part divided in two if there are three apps; the second app gets [side] of it. */
fun CarLayout.split(apps: SplitApps, fraction: Float, handleSize: Int, side: Float = .5f): SplitLayout {
    val parts = split(fraction, handleSize)
    if (apps.third == null) return parts
    val both = parts.second
    return if (stacked) {
        val x = both.left + ((both.width() - handleSize) * side).toInt()
        parts.copy(
            second = Rect(both.left, both.top, x, both.bottom), sideHandle = Rect(x, both.top, x + handleSize, both.bottom),
            third = Rect(x + handleSize, both.top, both.right, both.bottom)
        )
    } else {
        val y = both.top + ((both.height() - handleSize) * side).toInt()
        parts.copy(
            second = Rect(both.left, both.top, both.right, y), sideHandle = Rect(both.left, y, both.right, y + handleSize),
            third = Rect(both.left, y + handleSize, both.right, both.bottom)
        )
    }
}

fun SplitLayout.of(apps: SplitApps, app: String): Rect? = when (app) {
    apps.first -> first
    apps.second -> second
    apps.third -> third
    else -> null
}

/**
 * Where the apps in [present] go while others of [apps] are missing. They stay where they are if
 * possible; there are no handles, so their places go to one of the sides.
 */
fun CarLayout.partialSplit(apps: SplitApps, fraction: Float, handleSize: Int, present: Set<String>, side: Float = .5f): PartialSplit {
    val parts = split(apps, fraction, handleSize, side)
    val both = split(fraction, handleSize).second
    fun Rect.withHandle() = Rect(this).apply { union(parts.handle) }
    fun Rect.withSideHandle() = Rect(this).apply { parts.sideHandle?.let(::union) }
    val others = listOfNotNull(apps.second, apps.third).filter { it in present }
    return when {
        apps.first !in present && others.isEmpty() -> PartialSplit(emptyMap(), content)
        apps.first !in present ->
            PartialSplit(if (others.size == 1) mapOf(others[0] to both) else mapOf(others[0] to parts.second.withSideHandle(), others[1] to parts.third!!), parts.first.withHandle())
        others.isEmpty() -> PartialSplit(mapOf(apps.first to parts.first), both.withHandle())
        else -> PartialSplit(
            mapOf(apps.first to parts.first.withHandle(), others[0] to parts.of(apps, others[0])!!),
            (if (others[0] == apps.second) parts.third ?: both else parts.second).withSideHandle()
        )
    }
}

/**
 * The corners to round of [windows], topmost first; those marked false only hide what is below them.
 * Three numbers for each: x, y and which corner, clockwise from the top left.
 */
fun roundCorners(windows: List<Pair<Rect, Boolean>>, radius: Int): IntArray = buildList {
    windows.forEachIndexed { i, (window, round) ->
        if (!round) return@forEachIndexed
        val points = listOf(window.left to window.top, window.right to window.top, window.right to window.bottom, window.left to window.bottom)
        points.forEachIndexed { which, (x, y) ->
            // A handle is narrower than the radius; what lies next to it does not cover it.
            val width = minOf(radius, window.width())
            val height = minOf(radius, window.height())
            val left = if (x == window.left) x else x - width
            val top = if (y == window.top) y else y - height
            val covered = windows.take(i).any { Rect.intersects(it.first, Rect(left, top, left + width, top + height)) }
            if (!covered) addAll(listOf(x, y, which))
        }
    }
}.toIntArray()

/** Dragging close to an edge closes that app, like Samsung's split screen; the middle is easy to hit. */
fun splitChoice(fraction: Float, smallest: Float = SMALLEST): SplitChoice = when {
    fraction < CLOSE_AT -> SplitChoice.OnlySecond
    fraction > 1 - CLOSE_AT -> SplitChoice.OnlyFirst
    fraction in 0.46f..0.54f -> SplitChoice.Resize(0.5f)
    else -> SplitChoice.Resize(fraction.coerceIn(smallest, 1 - smallest))
}

private const val CLOSE_AT = 0.14f
private const val SMALLEST = 0.25f
/** For the two small ones of three apps, which have less to share. */
const val SMALLEST_SIDE = 0.35f

/** Where letters for the knob go: over the side away from [typingIn], the window with the text field, or else on the right, because most apps search on the left. */
fun CarLayout.letterWheel(typingIn: Rect?): Rect {
    val inset = 8 * densityDpi / 160
    val area = Rect(content).apply { inset(inset, inset) }
    val half = typingIn != null && !Rect(typingIn).contains(content.centerX(), content.centerY())
    if (stacked) {
        val height = minOf(area.width(), area.height() * 45 / 100)
        return if (half && typingIn!!.centerY() > content.centerY()) Rect(area.left, area.top, area.right, area.top + height)
        else Rect(area.left, area.bottom - height, area.right, area.bottom)
    }
    val width = minOf(area.height(), area.width() * 45 / 100)
    return if (half && typingIn!!.centerX() > content.centerX()) Rect(area.left, area.top, area.left + width, area.bottom)
    else Rect(area.right - width, area.top, area.right, area.bottom)
}
