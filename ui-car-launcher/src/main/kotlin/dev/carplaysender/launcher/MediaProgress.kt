package dev.carplaysender.launcher

import androidx.compose.runtime.withFrameNanos
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin
import dev.carplaysender.dashboard.oneui.OneUiDuration
import dev.carplaysender.dashboard.oneui.OneUiEasing
import dev.carplaysender.dashboard.style.Style

/*
 * The progress bar of One UI 9's media player. Sizes and colours are measured from the quick panel
 * of a Galaxy S25 Ultra: a 5dp track, a 16dp thumb with a 2dp white ring and a glow, a gap of 3.5dp
 * before the rest of the track (white, 40%), and while music plays, waves up to 12dp high above the
 * played part. Samsung takes the colour from the cover. The times below are larger than Samsung's
 * 10dp, to be readable in a car.
 */

/** How far the song is. Only shown, not dragged: too fine a target while driving. */
@Composable
internal fun MediaProgress(progress: TrackProgress, art: ImageBitmap?, moving: Boolean) {
    val position by produceState(progress.positionAt(SystemClock.elapsedRealtime()), progress) {
        while (true) {
            value = progress.positionAt(SystemClock.elapsedRealtime())
            if (progress.speed <= 0f || value >= progress.durationMs) break
            delay(1000 - value % 1000)
        }
    }
    val fallback = Style.colors.accent
    val color = remember(art, fallback) { art?.let { vividColor(it.asAndroidBitmap()) }?.let(::Color) ?: fallback }
    val swell by animateFloatAsState(if (moving) 1f else 0f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default), label = "waves")
    var seconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        // In step with the display and by the real time, or the waves would jerk. No more often than a
        // car shows pictures, because each has to be encoded.
        var last = 0L
        while (moving) withFrameNanos { now ->
            if (last == 0L) last = now
            if (now - last >= WAVE_FRAME_NANOS) {
                seconds += ((now - last) / 1e9f).coerceAtMost(.1f)
                last = now
            }
        }
    }
    val fraction = position.toFloat() / progress.durationMs
    Column(Modifier.fillMaxWidth().padding(top = 2.dp).semantics(mergeDescendants = true) { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
        val wavy = Style.expressive
        val accent = Style.colors.accent
        val wavyTrack = accent.copy(alpha = .24f)
        val trackColor = if (Style.colors.isDark) Color.White.copy(alpha = .4f) else Color.Black.copy(alpha = .14f)
        val timeColor = if (Style.colors.isDark) Color(0xB3FAFAFA) else Style.colors.onSurfaceVariant
        Canvas(Modifier.fillMaxWidth().height(24.dp)) {
            if (wavy) drawWavyBar(fraction, accent, wavyTrack, swell, seconds) else drawBar(fraction, color, trackColor, swell, seconds)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(trackTime(position), style = Style.type.caption, color = timeColor, maxLines = 1)
            Text(trackTime(progress.durationMs), style = Style.type.caption, color = timeColor, maxLines = 1)
        }
    }
}

private fun DrawScope.drawBar(fraction: Float, color: Color, trackColor: Color, swell: Float, seconds: Float) {
    val track = 5.dp.toPx()
    val radius = 8.dp.toPx()
    val middle = size.height - radius
    val top = middle - track / 2
    val round = CornerRadius(track / 2)
    val thumb = radius + (size.width - radius * 2) * fraction

    val rest = thumb + radius + 3.5.dp.toPx()
    if (rest < size.width - track) drawRoundRect(trackColor, Offset(rest, top), Size(size.width - rest, track), round)

    if (swell > 0f) {
        // Shortly after the start there is no room for full waves.
        val height = 12.dp.toPx() * swell * (thumb / 48.dp.toPx()).coerceAtMost(1f)
        val pale = lerp(color, Color.White, .65f)
        drawPath(wave(thumb, top, height, seconds, WAVES[0]), color.copy(alpha = .9f))
        drawPath(wave(thumb, top, height, seconds, WAVES[1]), pale.copy(alpha = .75f))
        drawPath(wave(thumb, top, height, seconds, WAVES[2]), Color.White.copy(alpha = .35f))
    }
    drawRoundRect(color, Offset(0f, top), Size(thumb, track), round)

    val centre = Offset(thumb, middle)
    val glow = radius + 7.dp.toPx()
    drawCircle(Brush.radialGradient(0f to color.copy(alpha = .6f), radius / glow to color.copy(alpha = .55f), 1f to Color.Transparent, center = centre, radius = glow), glow, centre)
    drawCircle(Color.White, radius, centre)
    drawCircle(color, radius - 2.dp.toPx(), centre)
}

/** @param bumps how many fit in the played part, [speed] in turns per second */
private class Wave(val height: Float, val bumps: Float, val speed: Float, val start: Float)

private val WAVES = listOf(Wave(1f, 1.1f, .23f, 0f), Wave(.8f, 1.4f, -.17f, .35f), Wave(.55f, 1.9f, .31f, .6f))

/** A wave standing on [base] up to [end], flat at both ends. It begins after the track's round end, which it would square off. */
private fun DrawScope.wave(end: Float, base: Float, height: Float, seconds: Float, wave: Wave) = Path().apply {
    val start = 5.dp.toPx()
    moveTo(start, base + 1)
    for (i in 0..WAVE_STEPS) {
        val x = i / WAVE_STEPS.toFloat()
        val ends = sin(PI * x).toFloat().let { it * it }
        val swing = .5f + .5f * sin(2 * PI * (wave.bumps * x + wave.speed * seconds + wave.start)).toFloat()
        lineTo(start + x * (end - start), base - height * wave.height * ends * swing)
    }
    lineTo(end, base + 1)
    close()
}

/**
 * The cover's most noticeable colour, as bright as Samsung makes it; null for a cover without any.
 * Colourful pixels count more than many dull ones, so skin and wood do not win over a purple dress.
 */
internal fun vividColor(art: Bitmap): Int? {
    val small = Bitmap.createScaledBitmap(art, 32, 32, true).let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
    val pixels = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
    val weights = FloatArray(HUES)
    val hsv = FloatArray(3)
    for (pixel in pixels) {
        android.graphics.Color.colorToHSV(pixel, hsv)
        val colourful = hsv[1] * hsv[2]
        if (colourful < .08f) continue
        // Orange to yellow-brown is what skin, hair and wood look like.
        val common = if (hsv[0] in 10f..50f && colourful < .6f) .25f else 1f
        weights[(hsv[0] / 360 * HUES).toInt().coerceIn(0, HUES - 1)] += colourful * common
    }
    fun around(i: Int) = weights[(i + HUES - 1) % HUES] + weights[i] + weights[(i + 1) % HUES]
    val best = weights.indices.maxByOrNull(::around) ?: return null
    if (around(best) < 4f) return null
    return android.graphics.Color.HSVToColor(floatArrayOf((best + .5f) * 360 / HUES, .8f, 1f))
}

private const val HUES = 24
private const val WAVE_STEPS = 48
/** 30 a second, with room for a display that is a little early. */
private const val WAVE_FRAME_NANOS = 31_000_000L
