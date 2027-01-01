package dev.carplaysender.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LetterWheelTest {
    @Test
    fun `turning goes around in both directions`() {
        assertEquals("c", LetterWheel().turn(2).key)
        assertEquals(LetterWheel.SPACE, LetterWheel().turn(-1).key)
        assertEquals("a", LetterWheel().turn(-1).turn(1).key)
        assertEquals("z", LetterWheel().turn(25).key)
        assertEquals(LetterWheel.DONE, LetterWheel().turn(26).key)
    }

    @Test
    fun `changing the letters keeps the letter or the special key`() {
        val m = LetterWheel().turn(12)
        assertEquals("M", m.show(LetterWheel.Page.UPPER).key)
        assertEquals("1", m.show(LetterWheel.Page.SYMBOLS).key)
        for (special in LetterWheel.SPECIAL) {
            val wheel = LetterWheel().let { it.copy(selected = it.keys.indexOf(special)) }
            assertEquals(special, wheel.show(LetterWheel.Page.SYMBOLS).key)
            assertEquals(special, wheel.show(LetterWheel.Page.SYMBOLS).show(LetterWheel.Page.UPPER).key)
        }
    }

    @Test
    fun `a touch finds the key that is drawn there`() {
        for (page in LetterWheel.Page.entries) {
            val wheel = LetterWheel(page)
            val shape = WheelShape(450, 400, wheel.keys.size)
            wheel.keys.indices.forEach { assertEquals(LetterWheel.Spot.Key(it), wheel.spotAt(shape.x(it), shape.y(it), 450, 400)) }
            assertEquals(LetterWheel.Spot.Middle, wheel.spotAt(225f, 200f, 450, 400))
            assertEquals(LetterWheel.Spot.Above, wheel.spotAt(225f, 200f - shape.disc * .7f, 450, 400))
            assertEquals(LetterWheel.Spot.Below, wheel.spotAt(225f, 200f + shape.disc * .7f, 450, 400))
            assertNull(wheel.spotAt(2f, 2f, 450, 400))
        }
    }

    @Test
    fun `it is laid out like a Mini's, with a below the special keys at the right`() {
        val shape = WheelShape(400, 400, 29)
        assertTrue(shape.x(27) > 360 && shape.y(27) == 200f)
        assertTrue("a is below them", shape.y(0) > shape.y(28) && shape.x(0) > 300)
        assertTrue("z is above them", shape.y(25) < shape.y(26) && shape.x(25) > 300)
    }
}
