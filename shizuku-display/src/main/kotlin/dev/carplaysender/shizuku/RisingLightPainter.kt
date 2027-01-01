package dev.carplaysender.shizuku

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Bixby's light: it rises from the lower edge in blue, and then violet and pink drift through it.
 * Painted small and enlarged by the display, like [GlowPainter].
 */
internal class RisingLightPainter(private val width: Int, private val height: Int) : LightPainter {
    private class Cloud(val place: Float, val drift: Float, val speed: Float, val size: Float, color: Int) {
        val shader = RadialGradient(0f, 0f, 1f, intArrayOf(color, color and 0xFFFFFF or (0x8C shl 24), color and 0xFFFFFF), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        val paint = Paint().apply { shader = this@Cloud.shader }
    }

    private val clouds = listOf(
        Cloud(.16f, .10f, .11f, .36f, Color.rgb(44, 84, 240)),
        Cloud(.84f, .12f, .09f, .34f, Color.rgb(222, 136, 190)),
        Cloud(.62f, .16f, .13f, .34f, Color.rgb(128, 98, 236)),
        Cloud(.38f, .20f, .17f, .32f, Color.rgb(66, 150, 255))
    )
    private val fade = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        shader = LinearGradient(0f, height * .42f, 0f, height.toFloat(), intArrayOf(0, 0x59000000, 0xE6000000.toInt()), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
    }
    private val place = Matrix()

    override fun paint(canvas: Canvas, seconds: Float) {
        val risen = 1 - (1 - (seconds / RISE_S).coerceIn(0f, 1f)).pow(3)
        for ((i, cloud) in clouds.withIndex()) {
            val swing = sin(2 * PI * (cloud.speed * seconds + i * .27)).toFloat()
            val breath = 1 + .14f * sin(2 * PI * (.31 * seconds + i * .4)).toFloat()
            place.setScale(width * cloud.size, height * .5f * breath * risen.coerceAtLeast(.01f))
            place.postTranslate(width * (cloud.place + cloud.drift * swing), height * 1.02f)
            cloud.shader.setLocalMatrix(place)
            // The pink one comes last, as on the phone.
            cloud.paint.alpha = if (i == 1) (255 * ((seconds - .6f) / 1.2f).coerceIn(0f, 1f)).toInt() else 255
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), cloud.paint)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fade)
    }

    private companion object {
        const val RISE_S = .8f
    }
}
