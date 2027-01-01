package dev.carplaysender.dashboard.oneui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/**
 * One UI's loading indicator: four dots that fall into the middle, swell, and jump out again, while
 * they turn twice. Times, curves and colours as measured in Samsung's apps; 60dp, or 24dp in a row.
 */
@Composable
fun OneUiLoader(modifier: Modifier = Modifier, size: Dp = 60.dp) {
    // Read while drawing only, so that nothing is composed again for a frame.
    val time = rememberInfiniteTransition(label = "loader").animateFloat(0f, LOOP_MS, infiniteRepeatable(tween(LOOP_MS.toInt(), easing = LinearEasing)), label = "time")
    Canvas(modifier.size(size).progressSemantics()) {
        val now = time.value
        val scale = .4f * size.toPx() / 96f * loaderScale(now)
        withTransform({
            translate(center.x, center.y)
            scale(scale, scale, Offset.Zero)
            rotate(720f * now / LOOP_MS, Offset.Zero)
        }) {
            for (dot in DOTS) {
                val place = dot.direction * loaderDistance(now)
                translate(place.x, place.y) { drawCircle(dot.brush, DOT_RADIUS, Offset.Zero, alpha = phased(now, 1f, dot.faded, Fade, Fade)) }
            }
        }
    }
}

private const val FALL_MS = 633f
private const val SWELL_MS = 466f
private const val JUMP_MS = 700f
private const val LOOP_MS = 2_000f
private const val DOT_RADIUS = 28f * .95f

/** How far the dots are from the middle, in a picture 240 wide. They shoot a little past their closest point. */
internal fun loaderDistance(ms: Float): Float = when {
    ms < FALL_MS -> lerp(84f, 40f, Fall.transform(ms / FALL_MS))
    ms < FALL_MS + SWELL_MS -> {
        val way = 37.32f * Settle.transform((ms - FALL_MS) / SWELL_MS)
        if (way < 36.16f) 40f - way else 3.84f + (way - 36.16f)
    }
    ms < FALL_MS + SWELL_MS + JUMP_MS -> lerp(5f, 84f, Jump.transform((ms - FALL_MS - SWELL_MS) / JUMP_MS))
    else -> 84f
}

internal fun loaderScale(ms: Float): Float = phased(ms, 1f, 2f, Swell, Shrink)

/** [rest] while falling and waiting, [peak] when the dots are together. */
private fun phased(ms: Float, rest: Float, peak: Float, there: Easing, back: Easing): Float = when {
    ms < FALL_MS -> rest
    ms < FALL_MS + SWELL_MS -> lerp(rest, peak, there.transform((ms - FALL_MS) / SWELL_MS))
    ms < FALL_MS + SWELL_MS + JUMP_MS -> lerp(peak, rest, back.transform((ms - FALL_MS - SWELL_MS) / JUMP_MS))
    else -> rest
}

private val Fall = CubicBezierEasing(.497f, 0f, .833f, .571f)
private val Settle = CubicBezierEasing(.344f, .83f, .605f, 1f)
private val Jump = CubicBezierEasing(.117f, .126f, .312f, 1f)
private val Swell = CubicBezierEasing(.499f, 0f, .765f, 1f)
private val Shrink = CubicBezierEasing(.091f, 0f, 0f, 1f)
private val Fade = CubicBezierEasing(.497f, .763f, .605f, 1f)

/** @param faded how opaque the dot is when all are together */
private class Dot(val direction: Offset, val faded: Float, start: Offset, end: Offset, vararg colors: Pair<Float, Color>) {
    val brush = Brush.linearGradient(*colors, start = start, end = end)
}

private val DOTS = listOf(
    Dot(
        Offset(-1f, 0f), .45f, Offset(22.96f, 80.87f), Offset(-9.16f, -97.58f),
        0f to Color(0xE63DCC87), .25f to Color(0xE63BA3C3), .5f to Color(0xE6387AFF), .806f to Color(0xB7398AE8), 1f to Color(0x993BA3C3)
    ),
    Dot(Offset(0f, -1f), .7f, Offset(-15.84f, -8.05f), Offset(39.41f, 9.76f), 0f to Color(0x993BA3C3), .612f to Color(0x993CB3AC), 1f to Color(0x993DCC87)),
    Dot(Offset(1f, 0f), .55f, Offset(9.47f, -29.21f), Offset(-5.48f, 32.39f), 0f to Color(0x99387AFF), .612f to Color(0xC83A92DB), 1f to Color(0xE63CB9A2)),
    Dot(Offset(0f, 1f), .7f, Offset(-16.32f, 9.57f), Offset(69.63f, -33.02f), 0f to Color(0xE63DCC87), .612f to Color(0xE63DC591), 1f to Color(0xE63CB9A2))
)
