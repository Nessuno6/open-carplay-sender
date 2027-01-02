package dev.carplaysender.shizuku

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceControl
import android.view.animation.PathInterpolator

/**
 * Pictures over everything on the car display. Android only rounds windows on the phone's own
 * screen, so this paints over the corners of the apps. While the user resizes a split screen it
 * covers the apps, which would flicker and lag behind the finger.
 *
 * These are bare surfaces, not windows: they never take touches, and a process started by the shell
 * lacks what Android's views need.
 */
internal class CarOverlay(private val displayId: Int, private val width: Int, private val height: Int) {
    private val thread = HandlerThread("CarOverlay").apply { start() }
    private val handler = Handler(thread.looper)
    /** Below all windows: One UI cuts their corners off, and nothing would be black there. */
    private val backdrop = Layer("CarBackdrop", Int.MIN_VALUE + 10)
    private var backdropColor: Int? = null
    private val corners = Layer("CarCorners", TOP)
    private val wheel = Layer("CarWheel", TOP + 1)
    private val cards = Layer("CarCards", TOP + 2)
    private val light = Layer("CarGlow", TOP + 3, GLOW_SCALE)
    private val around by lazy { GlowPainter(width / GLOW_SCALE, height / GLOW_SCALE) }
    private val fromBelow by lazy { RisingLightPainter(width / GLOW_SCALE, height / GLOW_SCALE) }
    private var glowPainter: LightPainter? = null
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var radius = 0f
    private var icons = emptyList<Bitmap>()

    /** @param points three numbers for each corner: x, y and which corner, clockwise from the top left */
    fun setCorners(points: IntArray, newRadius: Int, color: Int, floating: Rect?, frameWidth: Int) = post {
        radius = newRadius.toFloat()
        if (color != backdropColor) {
            backdrop.draw { it.drawColor(color) }
            backdropColor = color
            // Readable on both looks.
            grip.color = if (Color.luminance(color) > .5f) Color.BLACK else Color.WHITE
        }
        back.color = color
        if (points.isEmpty() && floating == null) return@post corners.hide()
        // What a round corner at the top left leaves out.
        val corner = Path().apply {
            moveTo(0f, 0f)
            lineTo(radius, 0f)
            arcTo(0f, 0f, 2 * radius, 2 * radius, 270f, -90f, false)
            close()
        }
        corners.draw { canvas ->
            for (i in 0 until points.size / 3) {
                canvas.save()
                canvas.translate(points[i * 3].toFloat(), points[i * 3 + 1].toFloat())
                canvas.rotate(90f * points[i * 3 + 2])
                canvas.drawPath(corner, back)
                canvas.restore()
            }
            if (floating != null) canvas.drawPath(frame(floating, frameWidth.toFloat()), back)
        }
    }

    private fun frame(window: Rect, width: Float) = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        addRoundRect(window.left - width, window.top - width, window.right + width, window.bottom + width, radius, radius, Path.Direction.CW)
        addRoundRect(RectF(window), radius - width, radius - width, Path.Direction.CW)
    }

    /** Covers [panes] with cards that show [newIcons]; null keeps the icons of before. */
    fun cover(area: Rect, panes: List<Rect>, newIcons: List<Bitmap>?, cardColor: Int) = post {
        handler.removeCallbacks(fade)
        if (newIcons != null) icons = newIcons.map(::readable)
        card.color = cardColor
        cards.draw { canvas ->
            canvas.drawRect(area, back)
            val box = RectF()
            panes.forEachIndexed { i, pane ->
                box.set(pane)
                canvas.drawRoundRect(box, radius, radius, card)
                val half = minOf(pane.width() * .3f, pane.height() * .3f, radius * 1.7f)
                val icon = icons.getOrNull(i) ?: return@forEachIndexed
                box.set(pane.exactCenterX() - half, pane.exactCenterY() - half, pane.exactCenterX() + half, pane.exactCenterY() + half)
                canvas.drawBitmap(icon, null, box, image)
            }
            if (panes.size > 1) drawGrip(canvas, panes[0], Rect(panes[1]).apply { panes.drop(2).forEach(::union) })
            if (panes.size > 2) drawGrip(canvas, panes[1], panes[2])
        }
    }

    private fun readable(picture: Bitmap) = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) else picture

    /** A split handle's bar, in the gap between two parts of the same width or height. */
    private fun drawGrip(canvas: Canvas, first: Rect, second: Rect) {
        val long = radius * 1.08f
        val thick = radius * .1f
        val stacked = second.top >= first.bottom
        val x = if (stacked) first.exactCenterX() else (first.right + second.left) / 2f
        val y = if (stacked) (first.bottom + second.top) / 2f else first.exactCenterY()
        val (halfWidth, halfHeight) = if (stacked) long to thick else thick to long
        canvas.drawRoundRect(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight, thick, thick, grip)
    }

    /** @param picture drawn by the app, because a process started by the shell has no fonts */
    fun showWheel(area: Rect, picture: Bitmap) = post {
        wheel.draw { it.drawBitmap(readable(picture), null, area, image) }
    }

    fun hideWheel() = post { wheel.hide() }

    private var fadeStart = 0L

    /** Shows the apps again, once they had time to draw at their new size. */
    fun uncoverSoon() = post {
        handler.removeCallbacks(fade)
        fadeStart = SystemClock.uptimeMillis() + REDRAW_MS
        handler.postAtTime(fade, fadeStart)
    }

    private val fade: Runnable = object : Runnable {
        override fun run() {
            val done = ((SystemClock.uptimeMillis() - fadeStart) / FADE_MS.toFloat()).coerceIn(0f, 1f)
            if (done >= 1f) return cards.hide()
            cards.setAlpha(1f - EASING.getInterpolation(done))
            handler.postDelayed(this, FRAME_MS)
        }
    }

    private var glowing = false
    private var glowStrength = 0f
    private var glowStart = 0L

    /** @param kind one of the LIGHT constants of the service */
    fun glow(kind: Int) = post {
        val painter = when (kind) {
            ICarDisplayService.LIGHT_AROUND -> around
            ICarDisplayService.LIGHT_FROM_BELOW -> fromBelow
            else -> null
        }
        // Enlarging a picture needs Android 13.
        if (Build.VERSION.SDK_INT < 33 || glowing == (painter != null) && (painter == null || painter == glowPainter)) return@post
        glowing = painter != null
        if (painter != null && (glowStrength == 0f || painter != glowPainter)) glowStart = SystemClock.uptimeMillis()
        if (painter != null) glowPainter = painter
        handler.removeCallbacks(shine)
        shine.run()
    }

    private val shine: Runnable = object : Runnable {
        override fun run() {
            val seconds = (SystemClock.uptimeMillis() - glowStart) / 1000f
            // Every picture is encoded and sent to the car, so it calms down after the start.
            val pause = if (seconds < LIVELY_S || !glowing) 33L else 66L
            glowStrength = (glowStrength + (if (glowing) pause / GLOW_IN_MS else -pause / GLOW_OUT_MS)).coerceIn(0f, 1f)
            if (glowStrength == 0f) return light.hide()
            light.draw(glowStrength) { glowPainter?.paint(it, seconds) }
            handler.postDelayed(this, pause)
        }
    }

    fun remove() {
        post {
            handler.removeCallbacks(fade)
            handler.removeCallbacks(shine)
            light.remove()
            backdrop.remove()
            corners.remove()
            cards.remove()
            wheel.remove()
        }
        thread.quitSafely()
    }

    /** The apps work without these pictures, so a phone that refuses them only looks plainer. */
    private fun post(block: () -> Unit) {
        handler.post {
            try {
                block()
            } catch (e: Exception) {
                ServiceLog.w(TAG, "Could not draw over the car display", e)
            }
        }
    }

    /** @param scale how much larger the display shows it than it is painted */
    private inner class Layer(private val name: String, private val z: Int, private val scale: Int = 1) {
        private var control: SurfaceControl? = null
        private var surface: Surface? = null

        fun draw(alpha: Float = 1f, block: (Canvas) -> Unit) {
            val target = surface ?: create()
            val canvas = target.lockCanvas(null)
            try {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                block(canvas)
            } finally {
                target.unlockCanvasAndPost(canvas)
            }
            change { setVisibility(it, true).setAlpha(it, alpha) }
        }

        private fun create(): Surface {
            val created = SurfaceControl.Builder().setName(name).setBufferSize(width / scale, height / scale).setFormat(PixelFormat.TRANSLUCENT).build()
            control = created
            try {
                prepare()
                return Surface(created).also { surface = it }
            } catch (e: Exception) {
                remove() // or every further try would leave another one behind
                throw e
            }
        }

        private fun prepare() = change {
            SurfaceControl.Transaction::class.java.getMethod("setLayerStack", SurfaceControl::class.java, Int::class.java).invoke(this, it, displayId)
            // Android drops touches on apps below a picture of someone it does not trust.
            SurfaceControl.Transaction::class.java.getMethod("setTrustedOverlay", SurfaceControl::class.java, Boolean::class.java).invoke(this, it, true)
            setLayer(it, z)
            if (scale != 1 && Build.VERSION.SDK_INT >= 33) setScale(it, scale.toFloat(), scale.toFloat())
        }

        fun setAlpha(alpha: Float) = change { setAlpha(it, alpha) }

        fun hide() = change { setVisibility(it, false) }

        fun remove() {
            surface?.release()
            change { reparent(it, null) }
            control?.release()
            surface = null
            control = null
        }

        private fun change(block: SurfaceControl.Transaction.(SurfaceControl) -> Unit) {
            val target = control ?: return
            SurfaceControl.Transaction().use {
                it.block(target)
                it.apply()
            }
        }
    }

    private companion object {
        const val TAG = "CarOverlay"
        const val TOP = Int.MAX_VALUE - 10
        const val REDRAW_MS = 260L
        const val FADE_MS = 220L
        const val FRAME_MS = 16L
        const val GLOW_SCALE = 4
        const val GLOW_IN_MS = 350f
        const val GLOW_OUT_MS = 450f
        /** How long the light moves at full speed. */
        const val LIVELY_S = 4f
        val EASING = PathInterpolator(.22f, .25f, 0f, 1f)
    }
}
