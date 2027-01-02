package dev.carplaysender.launcher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import dev.carplaysender.dashboard.style.AppStyle
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration

/** Draws the windows with a call, also as pictures in build/call-card to look at. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CallCardTest {
    private val state = MutableStateFlow(CarUiState())
    private val host = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CarLauncherHost::class.java)) { self, method, args ->
        when (method.name) {
            "getState" -> state
            "equals" -> self === args[0]
            "hashCode" -> 1
            else -> null
        }
    } as CarLauncherHost

    @After
    fun close() { CarLauncher.host.value = null }

    private fun <T : Activity> picture(window: Class<T>, name: String, shown: CarUiState): Bitmap {
        state.value = shown
        CarLauncher.host.value = host
        val activity = Robolectric.buildActivity(window).setup().get()
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
        val view = activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val file = File("build/call-card/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return picture
    }

    /** Where most of the pixels of this colour are, as a share of the width; null if there are hardly any. */
    private fun Bitmap.find(color: Int): Float? {
        var count = 0
        var sum = 0L
        for (y in 0 until height) for (x in 0 until width) if (getPixel(x, y) == color) { count++; sum += x }
        return if (count < 100) null else sum.toFloat() / count / width
    }

    private val green = Color.parseColor("#42B885")
    private val red = Color.parseColor("#DC5B55")

    @Test
    @Config(qualifiers = "w380dp-h148dp-hdpi")
    fun answerIsOnTheLeftAndDeclineOnTheRight() {
        for (dark in listOf(true, false)) {
            val incoming = picture(CallActivity::class.java, "incoming-${if (dark) "dark" else "light"}", CarUiState(dark = dark, call = CarCall("Anna Rossi", CarCall.State.INCOMING)))
            assertTrue(incoming.find(green)!! < .3f)
            assertTrue(incoming.find(red)!! > .7f)
        }
    }

    @Test
    @Config(qualifiers = "w380dp-h148dp-hdpi")
    fun duringTheCallOnlyHangingUpIsLeft() {
        val since = System.currentTimeMillis() - 83_000
        val active = picture(CallActivity::class.java, "active", CarUiState(call = CarCall("+39 012 345 6789", CarCall.State.ACTIVE, since)))
        assertEquals(null, active.find(green))
        assertTrue(active.find(red)!! > .7f)
        picture(CallActivity::class.java, "muted", CarUiState(call = CarCall("Anna Rossi", CarCall.State.ACTIVE, since, muted = true)))
        picture(CallActivity::class.java, "expressive", CarUiState(style = AppStyle.EXPRESSIVE, call = CarCall("Anna Rossi", CarCall.State.INCOMING)))
    }

    @Test
    @Config(qualifiers = "w184dp-h577dp-hdpi")
    fun theSidebarShowsTheCall() {
        picture(SidebarActivity::class.java, "sidebar", CarUiState(call = CarCall("Anna Rossi", CarCall.State.ACTIVE, System.currentTimeMillis() - 83_000), car = CarScreenLink("MINI", null)))
    }
}
