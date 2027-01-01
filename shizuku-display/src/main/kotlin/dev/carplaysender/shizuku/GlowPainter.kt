package dev.carplaysender.shizuku

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.SweepGradient
import kotlin.math.exp
import kotlin.math.sin

internal interface LightPainter {
    fun paint(canvas: Canvas, seconds: Float)
}

/**
 * The light that runs around the edge of the screen while the assistant listens. Painted small and
 * enlarged by the display, which is cheap and makes it soft.
 */
internal class GlowPainter(private val width: Int, private val height: Int) : LightPainter {
    private val colors = SweepGradient(width / 2f, height / 2f, COLORS, null)
    private val turn = Matrix()
    private val light = Paint().apply { shader = colors }
    private val keepEdge = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val edge = edgeMask(width, height)

    override fun paint(canvas: Canvas, seconds: Float) {
        turn.setRotate(seconds * 110f, width / 2f, height / 2f)
        colors.setLocalMatrix(turn)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), light)
        // Breathes a little, like the assistant's own.
        keepEdge.alpha = (215 + 40 * sin(seconds * 3.2f)).toInt()
        canvas.drawBitmap(edge, 0f, 0f, keepEdge)
    }

    private companion object {
        /** Blue, violet and pink of Gemini; the first and last are the same, so that there is no seam. */
        val COLORS = intArrayOf(
            Color.rgb(66, 133, 244), Color.rgb(120, 110, 245), Color.rgb(190, 100, 225), Color.rgb(232, 96, 140),
            Color.rgb(160, 110, 240), Color.rgb(60, 170, 255), Color.rgb(66, 133, 244)
        )
    }
}

/** Opaque at the edges, clear in the middle. */
internal fun edgeMask(width: Int, height: Int): Bitmap {
    val reach = minOf(width, height) * .055f
    fun strength(distance: Int) = exp(-distance / reach)
    val pixels = IntArray(width * height) { i ->
        val x = strength(minOf(i % width, width - 1 - i % width))
        val y = strength(minOf(i / width, height - 1 - i / width))
        ((1 - (1 - x) * (1 - y)) * 255).toInt() shl 24
    }
    return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
}
