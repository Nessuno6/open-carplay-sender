package dev.carplaysender.launcher

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarLauncherTest {
    @Test
    fun `opening an app puts it first and keeps it once`() {
        assertEquals(listOf("a"), emptyList<String>().withNewest("a"))
        assertEquals(listOf("b", "a"), listOf("a").withNewest("b"))
        assertEquals(listOf("a", "c", "b"), listOf("c", "b", "a").withNewest("a"))
        assertEquals(6, (1..6).map { "$it" }.withNewest("new").size)
    }

    @Test
    fun `the split handle snaps to the middle, keeps apps usable and closes them at the edges`() {
        assertEquals(SplitChoice.Resize(.5f), splitChoice(.47f))
        assertEquals(SplitChoice.Resize(.6f), splitChoice(.6f))
        assertEquals(SplitChoice.Resize(.25f), splitChoice(.18f))
        assertEquals(SplitChoice.Resize(.75f), splitChoice(.84f))
        assertEquals(SplitChoice.OnlySecond, splitChoice(.05f))
        assertEquals(SplitChoice.OnlyFirst, splitChoice(.95f))
    }

    @Test
    fun `sidebar and content fill the display without overlapping`() {
        for ((width, height, dpi) in listOf(Triple(1280, 720, 200), Triple(800, 480, 133), Triple(2960, 1848, 513), Triple(720, 1280, 355))) {
            val layout = CarLauncher.layout(width, height, dpi)
            assertEquals(Rect(0, 0, layout.content.left, height), layout.sidebar)
            assertEquals(Rect(layout.sidebar.right, 0, width, height), layout.content)
            for (fraction in listOf(.25f, .5f, .62f, .75f)) {
                val parts = layout.split(fraction, 30)
                val both = Rect(parts.first).apply { union(parts.handle); union(parts.second) }
                assertEquals(layout.content, both)
                assertTrue("no overlap", !Rect.intersects(parts.first, parts.handle) && !Rect.intersects(parts.handle, parts.second))
                assertEquals(30, if (layout.stacked) parts.handle.height() else parts.handle.width())
            }
            assertTrue("sidebar takes at most a third", layout.sidebar.width() <= width / 3)
        }
    }
}
