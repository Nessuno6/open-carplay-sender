package dev.carplaysender.launcher

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.ui.graphics.asImageBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComboTest {
    private val three = SplitApps("maps", "music", "people")
    private val screens = listOf(Triple(1280, 720, 200), Triple(1280, 480, 133), Triple(800, 480, 133), Triple(720, 1280, 200))

    private fun catalog(vararg packages: String) =
        AppCatalog(packages.map { CarApp(it, it, "", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()) }, setOf("maps"), setOf("music"))

    private fun Rect.area() = width().toLong() * height()

    private fun assertFills(content: Rect, parts: Collection<Rect>) {
        for (a in parts) for (b in parts) if (a !== b) assertTrue("$a and $b overlap", !Rect.intersects(a, b))
        assertEquals(content.area(), parts.sumOf { it.area() })
        for (part in parts) assertTrue(content.contains(part))
    }

    @Test
    fun `three apps and their handles fill the content, the two small ones equally`() {
        for ((width, height, dpi) in screens) {
            val layout = CarLauncher.layout(width, height, dpi)
            val parts = layout.split(three, .7f, 30)
            assertFills(layout.content, listOf(parts.first, parts.handle, parts.second, parts.sideHandle!!, parts.third!!))
            assertEquals(1.0, parts.second.area().toDouble() / parts.third!!.area(), .02)
            assertEquals(.7, parts.first.area().toDouble() / (layout.content.area() - parts.handle.area()), .01)
            val uneven = layout.split(three, .7f, 30, side = .35f)
            assertFills(layout.content, listOf(uneven.first, uneven.handle, uneven.second, uneven.sideHandle!!, uneven.third!!))
            assertEquals(.35, uneven.second.area().toDouble() / (uneven.second.area() + uneven.third!!.area()), .01)
        }
    }

    @Test
    fun `whatever apps are missing, the others and the note fill the content`() {
        for ((width, height, dpi) in screens) for (apps in listOf(three, SplitApps("maps", "music"))) {
            val layout = CarLauncher.layout(width, height, dpi)
            for (bits in 0 until (1 shl apps.all.size) - 1) {
                val present = apps.all.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet()
                val parts = layout.partialSplit(apps, .7f, 30, present, side = .4f)
                assertEquals(present, parts.windows.keys)
                assertFills(layout.content, parts.windows.values + parts.free)
            }
        }
    }

    @Test
    fun `combinations use the chosen map and music apps`() {
        val catalog = catalog("maps", "music", "chat", FAVOURITES_APP)
        fun apps(vararg slots: String) = Combo(slots.toList()).apps(catalog, CarSettings())
        assertEquals(listOf(SplitApps("maps", "music"), SplitApps("maps", "music", FAVOURITES_APP), SplitApps("maps", FAVOURITES_APP)), Combo.DEFAULTS.map { it.apps(catalog, CarSettings()) })
        assertEquals(SplitApps("chat", "maps"), apps("chat", Combo.MAP))
        assertEquals("not installed", null, apps(Combo.MAP, "gone"))
        assertEquals("the same app twice", null, apps(Combo.MAP, "maps"))
        assertEquals("apps not loaded yet", null, Combo.DEFAULTS[0].apps(null, CarSettings()))
    }

    @Test
    fun `music in a small place becomes the music card`() {
        val catalog = catalog("maps", "music", "chat", FAVOURITES_APP)
        assertEquals(SplitApps("maps", PLAYER_APP, "chat"), SplitApps("maps", "music", "chat").withPlayer(catalog))
        assertEquals(SplitApps("maps", "chat", PLAYER_APP), SplitApps("maps", "chat", "music").withPlayer(catalog))
        assertEquals("large enough", SplitApps("music", "maps", "chat"), SplitApps("music", "maps", "chat").withPlayer(catalog))
        assertEquals("large enough", SplitApps("maps", "music"), SplitApps("maps", "music").withPlayer(catalog))
    }

    @Test
    fun `combinations survive being saved`() {
        for (combo in Combo.DEFAULTS + Combo(listOf("a.b", "c.d"), 50)) assertEquals(combo, Combo.decode(combo.encode()))
        for (broken in listOf("", "70", "70|a", "5|a|b", "x|a|b", "70|a|b|c|d")) assertEquals(broken, null, Combo.decode(broken))
    }

    @Test
    fun `initials come from the first and last name`() {
        assertEquals("AR", initials("Anna Maria Rossi"))
        assertEquals("M", initials("mamma"))
        assertEquals("B", initials("❤ Bea"))
        assertEquals("?", initials(""))
    }
}
