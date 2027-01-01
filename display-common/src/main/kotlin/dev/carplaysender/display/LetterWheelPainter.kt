package dev.carplaysender.display

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/** The colours of a [LetterWheel], from the launcher's look. */
data class WheelColors(val panel: Int, val disc: Int, val text: Int, val accent: Int, val onAccent: Int)

/** Draws a [LetterWheel] into an area of [width] by [height] pixels. */
class LetterWheelPainter(private val width: Int, private val height: Int, private val radius: Float) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }

    fun picture(wheel: LetterWheel, colors: WheelColors): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { paint(Canvas(it), wheel, colors) }

    private fun paint(canvas: Canvas, wheel: LetterWheel, colors: WheelColors) {
        val shape = WheelShape(width, height, wheel.keys.size)
        fill.color = colors.panel
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)

        fill.color = colors.accent
        val pill = shape.ring * .125f
        canvas.drawCircle(shape.x(wheel.selected), shape.y(wheel.selected), pill, fill)
        wheel.keys.forEachIndexed { i, key ->
            draw(canvas, key, shape.x(i), shape.y(i), shape.ring * .125f, if (i == wheel.selected) colors.onAccent else colors.text)
        }

        fill.color = colors.disc
        canvas.drawCircle(shape.centerX, shape.centerY, shape.disc, fill)
        draw(canvas, wheel.key, shape.centerX, shape.centerY, shape.disc * .68f, colors.text)

        val small = shape.disc * .22f
        val hint = shape.disc * .7f
        val soft = colors.text and 0xFFFFFF or (0xB0 shl 24)
        for ((page, side) in listOf(wheel.above to -1, wheel.below to 1)) {
            val y = shape.centerY + shape.disc * .62f * side
            draw(canvas, page.label, shape.centerX, y, small, soft)
            chevron(canvas, shape.centerX, y + small * 1.05f * side, small * .3f, 0f, side.toFloat(), soft)
        }
        draw(canvas, LetterWheel.DELETE, shape.centerX - hint, shape.centerY, small, soft)
        chevron(canvas, shape.centerX + hint, shape.centerY, small * .45f, 1f, 0f, soft)
    }

    private fun draw(canvas: Canvas, key: String, x: Float, y: Float, size: Float, color: Int) {
        line.color = color
        line.strokeWidth = size * .11f
        when (key) {
            LetterWheel.SPACE -> canvas.drawPath(Path().apply {
                moveTo(x - size * .45f, y + size * .05f)
                rLineTo(0f, size * .25f)
                rLineTo(size * .9f, 0f)
                rLineTo(0f, -size * .25f)
            }, line)
            LetterWheel.DELETE -> {
                canvas.drawPath(Path().apply {
                    moveTo(x - size * .6f, y)
                    rLineTo(size * .32f, -size * .36f)
                    rLineTo(size * .82f, 0f)
                    rLineTo(0f, size * .72f)
                    rLineTo(-size * .82f, 0f)
                    close()
                }, line)
                val cross = size * .14f
                canvas.drawLine(x + size * .12f - cross, y - cross, x + size * .12f + cross, y + cross, line)
                canvas.drawLine(x + size * .12f - cross, y + cross, x + size * .12f + cross, y - cross, line)
            }
            else -> {
                text.color = color
                text.textSize = if (key == LetterWheel.DONE) size * .9f else size * 1.15f
                val label = if (key == LetterWheel.DONE) "OK" else key
                canvas.drawText(label, x, y - (text.ascent() + text.descent()) / 2, text)
            }
        }
    }

    /** Points to (dx, dy). */
    private fun chevron(canvas: Canvas, x: Float, y: Float, size: Float, dx: Float, dy: Float, color: Int) {
        line.color = color
        line.strokeWidth = size * .35f
        canvas.drawPath(Path().apply {
            moveTo(x - dx * size * .5f - dy * size, y - dy * size * .5f - dx * size)
            lineTo(x + dx * size * .5f, y + dy * size * .5f)
            lineTo(x - dx * size * .5f + dy * size, y - dy * size * .5f + dx * size)
        }, line)
    }
}
