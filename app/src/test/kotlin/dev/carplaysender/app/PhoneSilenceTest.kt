package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSilenceTest {
    private val changes = mutableListOf<Boolean>()
    private val silence = PhoneSilence { changes += it }
    private var now = 0L

    private fun during(ms: Long, hasSound: Boolean, ringing: Boolean?) {
        val end = now + ms
        while (now < end) { silence.onSound(hasSound, ringing, now); now += 20 }
    }

    @Test
    fun staysQuietHoweverLongItRings() {
        during(40_000, hasSound = false, ringing = true)
        during(10_000, hasSound = true, ringing = false)
        during(30_000, hasSound = false, ringing = false) // the other person muted the call
        assertEquals(listOf(true), changes)
    }

    @Test
    fun letsThePhoneSoundAgainIfTheCarGetsNothing() {
        during(5_000, hasSound = false, ringing = true)
        during(5_900, hasSound = false, ringing = false)
        assertEquals(listOf(true), changes)
        during(500, hasSound = false, ringing = false)
        during(10_000, hasSound = true, ringing = false)
        assertEquals("and does not try again in this call", listOf(true, false), changes)
    }

    @Test
    fun waitsForAVoiceIfItCannotTellWhetherItRings() {
        during(20_000, hasSound = false, ringing = null)
        assertTrue(changes.isEmpty())
        during(5_000, hasSound = true, ringing = null)
        during(20_000, hasSound = false, ringing = null)
        assertEquals(listOf(true), changes)
    }

    @Test
    fun theRingingToneComesAndGoes() {
        val tone = RingingTone(8_000)
        val loud = (1..500).map { ByteArray(320).also(tone::fill).any { it != 0.toByte() } } // 10 seconds
        assertEquals(List(50) { true } + List(200) { false } + List(50) { true } + List(200) { false }, loud)
    }
}
