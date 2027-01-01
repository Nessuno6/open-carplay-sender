package dev.carplaysender.display

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The colours of a [LetterWheel], from the launcher's look. The special ones are for OK, delete and space. */
data class WheelColors(
    val panel: Int, val disc: Int, val onDisc: Int, val text: Int, val accent: Int, val onAccent: Int, val special: Int, val onSpecial: Int
)

/** Draws a [LetterWheel] into an area of [width] by [height] pixels. Each style of the launcher has its own. */
abstract class LetterWheelPainter(protected val width: Int, protected val height: Int, private val radius: Float, protected val colors: WheelColors) {
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    /** @param pressed right after a key was pressed */
    fun picture(wheel: LetterWheel, pressed: Boolean = false): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
        val canvas = Canvas(it)
        fill.color = colors.panel
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, fill)
        paint(canvas, wheel, WheelShape(width, height, wheel.keys.size), pressed)
    }

    protected abstract fun paint(canvas: Canvas, wheel: LetterWheel, shape: WheelShape, pressed: Boolean)

    /** What pushing the knob does, inside the disc: the other letters above and below, delete, and close. */
    protected fun hints(canvas: Canvas, wheel: LetterWheel, shape: WheelShape, color: Int, weight: Int) {
        val small = shape.disc * .22f
        val side = shape.disc * .7f
        for ((page, way) in listOf(wheel.above to -1, wheel.below to 1)) {
            val y = shape.centerY + shape.disc * .62f * way
            draw(canvas, page.label, shape.centerX, y, small, color, weight)
            chevron(canvas, shape.centerX, y + small * 1.05f * way, small * .3f, 0f, way.toFloat(), color)
        }
        draw(canvas, LetterWheel.DELETE, shape.centerX - side, shape.centerY, small, color, weight)
        chevron(canvas, shape.centerX + side, shape.centerY, small * .45f, 1f, 0f, color)
    }

    protected fun draw(canvas: Canvas, key: String, x: Float, y: Float, size: Float, color: Int, weight: Int) {
        line.color = color
        line.strokeWidth = size * if (weight >= 700) .15f else if (weight < 400) .07f else .1f
        when (key) {
            LetterWheel.SPACE -> canvas.drawPath(Path().apply {
                moveTo(x - size * .45f, y - size * .08f)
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
                text.typeface = Typeface.create(Typeface.DEFAULT, weight, false)
                text.textSize = if (key == LetterWheel.DONE) size * .9f else size * 1.15f
                canvas.drawText(if (key == LetterWheel.DONE) "OK" else key, x, y - (text.ascent() + text.descent()) / 2, text)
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

    protected fun Int.withAlpha(part: Float) = this and 0xFFFFFF or ((part * 255).toInt().coerceIn(0, 255) shl 24)

    /** How many keys lie between two of them, the short way round. */
    protected fun distance(a: Int, b: Int, count: Int) = abs(a - b).let { min(it, count - it) }
}

/**
 * One UI: quiet, like its time picker and the dial of its stopwatch. The letters fade with their distance
 * from the chosen one, which is larger and in the accent colour, and a mark on the dial points to it.
 * Pressing gives way, like everything in One UI.
 */
class OneUiWheelPainter(width: Int, height: Int, radius: Float, colors: WheelColors) : LetterWheelPainter(width, height, radius, colors) {
    override fun paint(canvas: Canvas, wheel: LetterWheel, shape: WheelShape, pressed: Boolean) {
        val count = wheel.keys.size
        val size = shape.ring * .12f
        wheel.keys.forEachIndexed { i, key ->
            val far = distance(i, wheel.selected, count)
            val chosen = far == 0
            val color = if (chosen) colors.accent else colors.text.withAlpha((1f - far * .07f).coerceAtLeast(.5f))
            draw(canvas, key, shape.x(i), shape.y(i), size * if (chosen) (if (pressed) 1.3f else 1.55f) else if (far == 1) 1.08f else 1f, color, if (chosen) 700 else 400)
        }
        for (i in 0 until count) {
            val chosen = i == wheel.selected
            val dx = (shape.x(i) - shape.centerX) / shape.ring
            val dy = (shape.y(i) - shape.centerY) / shape.ring
            val inner = shape.disc * 1.09f
            val outer = shape.disc * if (chosen) 1.27f else 1.15f
            line.color = if (chosen) colors.accent else colors.text.withAlpha(.28f)
            line.strokeWidth = shape.ring * if (chosen) .022f else .01f
            canvas.drawLine(shape.centerX + dx * inner, shape.centerY + dy * inner, shape.centerX + dx * outer, shape.centerY + dy * outer, line)
        }
        val give = if (pressed) .95f else 1f
        fill.color = colors.disc
        canvas.drawCircle(shape.centerX, shape.centerY, shape.disc * give, fill)
        if (pressed) {
            fill.color = colors.onDisc.withAlpha(.12f)
            canvas.drawCircle(shape.centerX, shape.centerY, shape.disc * give, fill)
        }
        draw(canvas, wheel.key, shape.centerX, shape.centerY, shape.disc * .7f * give, if (pressed) colors.accent else colors.onDisc, 300)
        hints(canvas, wheel, shape, colors.onDisc.withAlpha(.62f), 400)
    }
}

/**
 * Material 3 Expressive: shapes and blocks of colour. The disc is a cookie that turns with the knob and has other
 * sides for other letters, the chosen key lies on a smaller one, and the special keys have a colour of their own.
 * Pressing makes both grow and the disc light up.
 */
class ExpressiveWheelPainter(width: Int, height: Int, radius: Float, colors: WheelColors) : LetterWheelPainter(width, height, radius, colors) {
    override fun paint(canvas: Canvas, wheel: LetterWheel, shape: WheelShape, pressed: Boolean) {
        val count = wheel.keys.size
        val size = shape.ring * .12f
        val turned = 2 * PI.toFloat() * wheel.selected / count
        // The chosen key's cookie is wider than a key, so the ones next to it make room.
        fun angle(i: Int): Float {
            val far = distance(i, wheel.selected, count)
            val way = if ((i - wheel.selected).mod(count) == far) 1 else -1
            return shape.angle(i) + if (far in 1..2) way * ROOM / far else 0f
        }
        fun x(i: Int) = shape.centerX + shape.ring * cos(angle(i))
        fun y(i: Int) = shape.centerY + shape.ring * sin(angle(i))
        for (i in count - LetterWheel.SPECIAL.size until count) {
            if (i == wheel.selected) continue
            fill.color = colors.special
            val half = size * .95f
            canvas.drawRoundRect(x(i) - half * 1.25f, y(i) - half * .8f, x(i) + half * 1.25f, y(i) + half * .8f, half * .55f, half * .55f, fill)
        }
        fill.color = colors.accent
        canvas.drawPath(cookie(x(wheel.selected), y(wheel.selected), shape.ring * if (pressed) .2f else .17f, 9, .08f, turned), fill)
        wheel.keys.forEachIndexed { i, key ->
            val chosen = i == wheel.selected
            draw(canvas, key, x(i), y(i), size * if (chosen) 1.3f else 1f, if (chosen) colors.onAccent else color(i, count), if (chosen) 900 else 600)
        }
        val (sides, depth) = when (wheel.page) {
            LetterWheel.Page.LOWER -> 12 to .045f
            LetterWheel.Page.UPPER -> 8 to .07f
            LetterWheel.Page.SYMBOLS -> 6 to .075f
        }
        val onDisc = if (pressed) colors.onAccent else colors.onDisc
        fill.color = if (pressed) colors.accent else colors.disc
        canvas.drawPath(cookie(shape.centerX, shape.centerY, shape.disc * if (pressed) 1.19f else 1.14f, sides, if (pressed) depth * 1.5f else depth, turned), fill)
        draw(canvas, wheel.key, shape.centerX, shape.centerY, shape.disc * if (pressed) .82f else .74f, onDisc, 900)
        hints(canvas, wheel, shape, onDisc.withAlpha(.8f), 700)
    }

    private companion object {
        const val ROOM = .07f
    }

    private fun color(index: Int, count: Int) = if (index >= count - LetterWheel.SPECIAL.size) colors.onSpecial else colors.text

    /** A circle with [sides] soft bumps; [depth] is how deep they are. */
    private fun cookie(x: Float, y: Float, radius: Float, sides: Int, depth: Float, turned: Float) = Path().apply {
        val steps = sides * 16
        for (i in 0 until steps) {
            val angle = 2 * PI.toFloat() * i / steps
            val r = radius * (1 - depth + depth * cos(angle * sides))
            val px = x + r * cos(angle + turned)
            val py = y + r * sin(angle + turned)
            if (i == 0) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }
}
