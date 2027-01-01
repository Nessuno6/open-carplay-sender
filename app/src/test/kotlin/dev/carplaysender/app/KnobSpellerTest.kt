package dev.carplaysender.app

import android.graphics.Rect
import dev.carplaysender.display.LetterWheel
import dev.carplaysender.display.WheelShape
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class KnobSpellerTest {
    private val typed = StringBuilder()
    private val clicks = mutableListOf<String>()
    private val speller = KnobSpeller(clicks::add) { typed.append(it) }
    private val area = Rect(600, 0, 1000, 400)

    private fun send(event: HidInputEvent) = speller.handle(event, 1000, 400)
    private fun press(key: CarButton) = send(HidInputEvent.Button(key, true)).also { send(HidInputEvent.Button(key, false)) }
    private fun push(up: Boolean = false, down: Boolean = false, left: Boolean = false, right: Boolean = false) =
        send(HidInputEvent.Dpad(up, down, left, right)).also { send(HidInputEvent.Dpad(false, false, false, false)) }
    private fun touch(x: Float, y: Float, down: Boolean) =
        send(HidInputEvent.MultiTouch(listOf(HidInputEvent.TouchPoint(1, down, x / 1000, y / 400))))

    @Test
    fun `turn, press and push type a word`() {
        speller.open(area)
        push(up = true)
        send(HidInputEvent.RotaryKnob(1)); press(CarButton.SELECT)
        push(down = true)
        assertEquals(LetterWheel.Page.SYMBOLS, speller.open.value!!.wheel.page)
        press(CarButton.SELECT)
        push(left = true)
        assertEquals("B1\b", typed.toString())
        assertEquals("every press can be heard", listOf("", "B", "", "1", "\b"), clicks)
        assertEquals("and seen", 5, speller.open.value!!.presses)
        assertTrue(push(right = true))
        assertNull("moved on", speller.open.value)
    }

    @Test
    fun `closed, it leaves everything to the apps`() {
        assertFalse(send(HidInputEvent.RotaryKnob(1)))
        assertFalse(press(CarButton.SELECT))
        assertFalse(push(up = true))
        assertFalse(touch(800f, 200f, true))
    }

    @Test
    fun `the press that opened the field types nothing, however often the car repeats it`() {
        assertFalse(send(HidInputEvent.Button(CarButton.SELECT, true)))
        speller.open(area)
        send(HidInputEvent.Button(CarButton.SELECT, true))
        assertEquals("", typed.toString())
        assertFalse("the app hears of the release", send(HidInputEvent.Button(CarButton.SELECT, false)))
        assertTrue(press(CarButton.SELECT))
        assertEquals("a", typed.toString())
    }

    @Test
    fun `OK and Back close it`() {
        speller.open(area)
        send(HidInputEvent.RotaryKnob(26)); press(CarButton.SELECT)
        assertEquals("\n", typed.toString())
        assertNull(speller.open.value)
        speller.open(area)
        assertTrue(press(CarButton.BACK))
        assertNull(speller.open.value)
    }

    @Test
    fun `tapping a letter types it, and a touch beside the wheel goes to the app`() {
        speller.open(area)
        val shape = WheelShape(400, 400, 29)
        assertTrue(touch(600 + shape.x(4), shape.y(4), true))
        assertTrue(touch(600 + shape.x(4), shape.y(4), false))
        assertEquals("e", typed.toString())
        assertTrue(touch(600 + shape.x(4), shape.y(4), true))
        assertTrue("slid off", touch(600 + shape.x(9), shape.y(9), false))
        assertEquals("e", typed.toString())
        assertNotNull(speller.open.value)
        assertFalse(touch(100f, 100f, true))
        assertFalse(touch(100f, 100f, false))
        assertNull(speller.open.value)
    }
}
