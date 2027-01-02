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
            val taskbar = layout.taskbar!!
            assertEquals(Rect(0, 0, layout.content.left, height), layout.sidebar)
            assertEquals(Rect(layout.sidebar.right, 0, width, taskbar.top), layout.content)
            assertEquals(Rect(layout.sidebar.right, layout.content.bottom, width, height), taskbar)
            assertEquals(Rect(layout.sidebar.right, 0, width, height), CarLauncher.layout(width, height, dpi, taskbar = false).content)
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

    @Test
    fun `the live map's card and the widgets never overlap`() {
        for ((width, height, dpi) in listOf(Triple(1280, 720, 200), Triple(1280, 480, 133), Triple(800, 480, 133), Triple(2960, 1848, 513))) {
            val layout = CarLauncher.layout(width, height, dpi)
            val home = layout.homeMapSplit()!!
            val windows = listOf(layout.sidebar, layout.taskbar!!, home.top, home.map, home.bar, home.widgets)
            for (a in windows) for (b in windows) if (a !== b) assertTrue("$a and $b overlap", !Rect.intersects(a, b))
            val left = Rect(home.top).apply { union(home.map); union(home.bar) }
            assertEquals(Rect(layout.content.left, layout.content.top, home.widgets.left, layout.content.bottom), left)
            assertEquals("no gap at the edge", layout.content.right, home.widgets.right)
            assertTrue("the map fills its card", home.map.height() > layout.content.height() * 9 / 10)
        }
        assertEquals(null, CarLauncher.layout(720, 1280, 355).homeMapSplit())
    }

    @Test
    fun `phone, messages and browser are the user's defaults, else Samsung's, else Google's`() {
        fun pinned(vararg installed: String) = AppCatalog(
            installed.map { CarApp(it, it, "", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()) }, emptySet(), emptySet(),
            defaultPhone = "other.phone", defaultMessages = "other.messages", defaultBrowser = "other.browser"
        ).pinnedApps(CarSettings(hiddenApps = setOf("hidden"))).map { it.packageName }

        val others = arrayOf("other.phone", "other.messages", "other.browser")
        val google = arrayOf("com.google.android.dialer", "com.google.android.apps.messaging", "com.android.chrome")
        val samsung = arrayOf("com.samsung.android.dialer", "com.samsung.android.messaging", "com.sec.android.app.sbrowser")
        assertEquals(others.toList(), pinned(*others, *google, *samsung))
        assertEquals(samsung.toList(), pinned(*google, *samsung))
        assertEquals(google.toList(), pinned(*google))
        assertEquals(emptyList<String>(), pinned("unrelated"))
    }

    @Test
    fun `the car's own buttons open the matching app`() {
        val packages = listOf("com.samsung.android.dialer", "com.samsung.android.messaging", "map", "music")
        val catalog = AppCatalog(packages.map { CarApp(it, it, "", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap()) }, setOf("map"), setOf("music"))
        fun opened(url: String) = catalog.appFor(url, CarSettings())?.packageName
        assertEquals("com.samsung.android.dialer", opened("mobilephone:"))
        assertEquals("com.samsung.android.messaging", opened("messages:"))
        assertEquals("map", opened("maps:"))
        assertEquals("music", opened("nowplaying:"))
        assertEquals(null, opened("unknown:"))
        assertEquals(null, opened(""))
    }

    @Test
    fun `the phone's own assistant answers until another is picked, and again once that is gone`() {
        fun assistant(name: String) = Assistant(name, name)
        val installed = listOf("gemini", "bixby").map(::assistant)
        assertEquals("gemini", Assistants.choose(installed, null)?.packageName)
        assertEquals("bixby", Assistants.choose(installed, "bixby")?.packageName)
        assertEquals("gemini", Assistants.choose(installed, "uninstalled")?.packageName)
        assertEquals(null, Assistants.choose(emptyList(), "bixby"))
    }

    @Test
    fun `a message and the assistant fit into the content on every screen`() {
        for ((width, height, dpi) in listOf(Triple(1280, 720, 200), Triple(1180, 480, 133), Triple(800, 480, 133), Triple(720, 1280, 200))) {
            val layout = CarLauncher.layout(width, height, dpi)
            assertTrue(layout.content.contains(layout.messageAlert()))
            assertTrue(layout.content.contains(layout.call()))
            assertTrue(layout.content.contains(layout.assistant()))
        }
    }

    @Test
    fun `all corners of visible apps are rounded, but none that another window covers`() {
        fun corners(vararg windows: Pair<Rect, Boolean>) = roundCorners(windows.toList(), 10).toList().chunked(3)
        val app = Rect(100, 0, 500, 300)
        assertEquals(listOf(listOf(100, 0, 0), listOf(500, 0, 1), listOf(500, 300, 2), listOf(100, 300, 3)), corners(app to true))
        assertEquals("next to each other", 8, corners(app to true, Rect(500, 0, 900, 300) to true).size)
        assertEquals("one behind the other", 4, corners(app to true, app to true).size)
        assertEquals("a message over the top right", listOf(0, 2, 3), corners(Rect(400, 0, 600, 50) to false, app to true).map { it[2] })
        assertEquals("windows that stay square", emptyList<Any>(), corners(app to false))
        val handle = Rect(100, 300, 500, 306) // lower than the radius
        assertEquals("a handle between two apps in front of it", 12, corners(app to true, Rect(100, 306, 500, 600) to true, handle to true).size)
    }

    @Test
    fun `a message nobody heard or saw offers no replies`() {
        val message = CarMessage("key", "app", "Anna", null, preview = null, replies = listOf("OK"))
        assertEquals(emptyList<String>(), message.offeredReplies)
        assertEquals(listOf("OK"), message.copy(preview = "Hi").offeredReplies)
        assertEquals(listOf("OK"), message.copy(state = CarMessage.State.READING).offeredReplies)
        assertEquals(listOf("OK"), message.copy(state = CarMessage.State.READ).offeredReplies)
        assertEquals(emptyList<String>(), message.copy(preview = "Hi", state = CarMessage.State.SENT).offeredReplies)
    }

    @Test
    fun `letters for the knob stay inside the content and off the app that is typed in`() {
        val wide = CarLauncher.layout(1180, 480, 133)
        val right = wide.letterWheel(wide.content)
        assertTrue(wide.content.contains(right) && right.centerX() > wide.content.centerX())
        val app = Rect(wide.content.centerX() + 10, 0, wide.content.right, wide.content.bottom)
        assertTrue(wide.letterWheel(app).centerX() < wide.content.centerX())
        val tall = CarLauncher.layout(800, 1280, 200)
        assertTrue(tall.content.contains(tall.letterWheel(null)) && tall.letterWheel(null).centerY() > tall.content.centerY())
    }
}
