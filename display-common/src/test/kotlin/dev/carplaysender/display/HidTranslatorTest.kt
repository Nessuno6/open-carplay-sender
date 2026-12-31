package dev.carplaysender.display

import android.view.KeyEvent
import android.view.MotionEvent
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.hid.HidInputEvent.TouchPoint
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class HidTranslatorTest {
    private val touch = HidTouchTranslator(1000, 500) { 0L }

    /** e.g. "POINTER_DOWN#1 0:(100,50) 1:(900,450)" */
    private fun send(vararg points: TouchPoint): List<String> {
        val out = mutableListOf<String>()
        touch.translate(points.toList()) { e ->
            val where = (0 until e.pointerCount).joinToString(" ") { "${e.getPointerId(it)}:(${e.getX(it).toInt()},${e.getY(it).toInt()})" }
            out += MotionEvent.actionToString(e.actionMasked).removePrefix("ACTION_").substringBefore("(") + "#${e.actionIndex} $where"
        }
        return out
    }

    private fun down(id: Int, x: Float, y: Float) = TouchPoint(id, true, x, y)
    private fun up(id: Int) = TouchPoint(id, false, 0f, 0f)

    @Test
    fun `a pinch becomes one two-finger gesture`() {
        assertEquals(listOf("DOWN#0 0:(100,50)"), send(down(0, .1f, .1f), up(1)))
        assertEquals(listOf("POINTER_DOWN#1 0:(100,50) 1:(900,450)"), send(down(0, .1f, .1f), down(1, .9f, .9f)))
        assertEquals(listOf("MOVE#0 0:(300,150) 1:(700,350)"), send(down(0, .3f, .3f), down(1, .7f, .7f)))
        // Lifting reports the last position, not the zeros head units send with "up".
        assertEquals(listOf("POINTER_UP#0 0:(300,150) 1:(700,350)"), send(up(0), down(1, .7f, .7f)))
        assertEquals(listOf("UP#0 1:(700,350)"), send(up(0), up(1)))
    }

    @Test
    fun `a contact missing from a report counts as lifted`() {
        send(down(0, .5f, .5f))
        assertEquals(listOf("UP#0 0:(500,250)"), send())
    }

    @Test
    fun `unchanged reports and the far edge are handled`() {
        assertEquals(listOf("DOWN#0 0:(999,499)"), send(down(0, 1f, 1f)))
        assertEquals(emptyList<String>(), send(down(0, 1f, 1f)))
    }

    @Test
    fun `cancel ends the gesture once`() {
        send(down(0, .5f, .5f))
        val actions = mutableListOf<Int>()
        touch.cancel { actions += it.actionMasked }
        touch.cancel { actions += it.actionMasked }
        assertEquals(listOf(MotionEvent.ACTION_CANCEL), actions)
    }

    private val translator = HidKeyTranslator()
    private fun keys(event: HidInputEvent) = translator.translate(event).map { it.keyCode to it.action }

    @Test
    fun `buttons, knob and D-pad become key presses`() {
        assertEquals(
            listOf(KeyEvent.KEYCODE_BACK to KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK to KeyEvent.ACTION_UP),
            keys(HidInputEvent.Button(CarButton.BACK, true))
        )
        assertEquals(emptyList<Pair<Int, Int>>(), keys(HidInputEvent.Button(CarButton.BACK, false)))
        assertEquals(emptyList<Pair<Int, Int>>(), keys(HidInputEvent.Dpad(up = false, down = false, left = false, right = false)))

        val left = translator.translate(HidInputEvent.RotaryKnob(-2))
        assertEquals(4, left.size)
        assertEquals(true, left.all { it.keyCode == KeyEvent.KEYCODE_TAB && it.isShiftPressed })
        assertEquals(false, translator.translate(HidInputEvent.RotaryKnob(1)).any { it.isShiftPressed })
        assertEquals(16, translator.translate(HidInputEvent.RotaryKnob(127)).size)
    }

    @Test
    fun `controls repeated in later reports are pressed once until released`() {
        val back = HidInputEvent.Button(CarButton.BACK, true)
        assertEquals(listOf(2, 0, 0, 2), listOf(back, back, back.copy(pressed = false), back).map { keys(it).size })
        val right = HidInputEvent.Dpad(up = false, down = false, left = false, right = true)
        val left = right.copy(left = true, right = false)
        val centre = right.copy(right = false)
        assertEquals(listOf(2, 0, 2, 0, 2), listOf(right, right, left, centre, left).map { keys(it).size })
    }

    @Test
    fun `growing contact ids map to small pointer ids, ten at most`() {
        assertEquals(listOf("DOWN#0 0:(500,250)"), send(down(200, .5f, .5f)))
        assertEquals(listOf("POINTER_DOWN#1 0:(500,250) 1:(100,50)"), send(down(200, .5f, .5f), down(201, .1f, .1f)))
        send(up(200), down(201, .1f, .1f))
        // The freed id is reused, and Android's id order follows the finger, not the slot.
        assertEquals(listOf("POINTER_DOWN#1 1:(100,50) 0:(500,250)"), send(down(201, .1f, .1f), down(202, .5f, .5f)))
        send()
        assertEquals(10, send(*Array(14) { down(300 + it, it / 20f, .5f) }).size)
    }
}
