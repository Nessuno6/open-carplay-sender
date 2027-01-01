package dev.carplaysender.launcher

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaProgressTest {
    /** The top [share] of the cover in one colour, the rest in another. */
    private fun cover(top: Int, share: Float, rest: Int): Bitmap {
        val pixels = IntArray(64 * 64) { if (it / 64 < 64 * share) top else rest }
        return Bitmap.createBitmap(pixels, 64, 64, Bitmap.Config.ARGB_8888)
    }

    private fun hue(color: Int) = FloatArray(3).also { Color.colorToHSV(color, it) }[0]

    @Test
    fun `the bar takes the cover's most colourful part`() {
        val purple = vividColor(cover(Color.rgb(110, 40, 130), .3f, Color.rgb(120, 85, 60)))!!
        assertTrue("${hue(purple)}", hue(purple) in 275f..305f)
        val blue = vividColor(cover(Color.rgb(20, 60, 200), 1f, 0))!!
        assertTrue("${hue(blue)}", hue(blue) in 215f..240f)
    }

    @Test
    fun `a cover without colours gives none`() {
        assertEquals(null, vividColor(cover(Color.BLACK, .5f, Color.rgb(200, 200, 200))))
    }
}
