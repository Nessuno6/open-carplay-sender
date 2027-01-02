package dev.carplaysender.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteWatchTest {
    private var off = false
    private var button = false
    private var turnedOff = 0

    private fun watch(repeats: Boolean) = MuteWatch({ off }, { if (repeats) off else button }, { off = true; turnedOff++ })

    /** As the call screen does it. */
    private fun press(mute: Boolean) { button = mute; off = mute }

    @Test
    fun ourOwnMuteDoesNotSilenceTheUserOnAPhoneThatCannotTellThemApart() {
        val watch = watch(repeats = true)
        repeat(3) { watch.check() }
        assertTrue(watch.isBlind)
        assertFalse("this kept the other person from hearing anything", watch.isMuted)
        assertEquals(1, turnedOff)
    }

    @Test
    fun theMuteButtonWorksWhereAndroidKnowsIt() {
        val watch = watch(repeats = false)
        watch.check()
        assertFalse(watch.isBlind || watch.isMuted)
        press(true); watch.check()
        assertTrue(watch.isMuted)
        press(false); watch.check()
        assertFalse(watch.isMuted)
        assertTrue("the phone's microphone stays off", off)
    }

    @Test
    fun aCallThatWasMutedBeforeStaysMuted() {
        press(true)
        val watch = watch(repeats = true)
        repeat(2) { watch.check() }
        assertTrue(watch.isMuted)
        press(false); watch.check()
        assertFalse(watch.isMuted)
        assertTrue(off)
    }
}
