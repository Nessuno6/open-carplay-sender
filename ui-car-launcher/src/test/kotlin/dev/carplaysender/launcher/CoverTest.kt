package dev.carplaysender.launcher

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverTest {
    private fun cover(color: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Test
    fun keepsThePictureUntilTheCoverLooksDifferent() {
        val cover = Cover()
        val red = cover.picture(cover(Color.RED))
        assertSame(red, cover.picture(cover(Color.RED)))
        assertNotSame(red, cover.picture(cover(Color.BLUE)))
        assertNull(cover.picture(null))
    }
}
