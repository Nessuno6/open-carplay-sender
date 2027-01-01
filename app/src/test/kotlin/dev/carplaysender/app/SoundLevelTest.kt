package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SoundLevelTest {
    private fun sound(samples: Int, value: Int) = ByteArray(samples * 2) { i -> (if (i % 2 == 0) value else value shr 8).toByte() }

    @Test
    fun tellsSilenceFromSpeechByTheSecond() {
        val level = SoundLevel(1000)
        level.add(sound(1000, 0))
        level.add(sound(1500, -16384))
        assertEquals("2.5 s, loudest -6 dB, by the second -91 -6", level.describe())
    }

    @Test
    fun saysWhenNothingIsHeard() {
        assertEquals("no sound", SoundLevel(1000).describe())
        val level = SoundLevel(1000)
        level.add(sound(1000, 3))
        assertEquals("1.0 s, loudest -81 dB, almost silent, by the second -81", level.describe())
    }
}
