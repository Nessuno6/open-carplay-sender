package dev.carplaysender.app

import dev.carplaysender.app.ScreenReturn.Answer.NEW_STREAM
import dev.carplaysender.app.ScreenReturn.Answer.NOTHING
import dev.carplaysender.app.ScreenReturn.Answer.TELL_AGAIN
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenReturnTest {
    private var time = 0L
    private val screen = ScreenReturn { time }

    private fun tapAfter(ms: Long) = run { time += ms; screen.onWanted() }

    @Test
    fun aTapThatComesWithTheChangeNeedsNothing() {
        time = 9_000
        screen.onReturned()
        assertEquals(NOTHING, tapAfter(17))
    }

    /** As in the log of a BYD: the screen came back, and two taps on CarPlay showed nothing. */
    @Test
    fun tappingAgainStartsANewStream() {
        screen.onReturned()
        assertEquals(TELL_AGAIN, tapAfter(4_750))
        assertEquals("a double tap", NOTHING, tapAfter(300))
        assertEquals(NEW_STREAM, tapAfter(18_500))
    }

    @Test
    fun startsOverOnceItWorkedOrMuchLater() {
        assertEquals(TELL_AGAIN, tapAfter(5_000))
        screen.onReturned()
        assertEquals(TELL_AGAIN, tapAfter(5_000))
        assertEquals(TELL_AGAIN, tapAfter(120_000))
    }
}
