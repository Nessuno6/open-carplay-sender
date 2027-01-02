package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenWithMusicTest {
    private val spoken = SpokenWithMusic(musicChannels = 2)

    private fun pcm(vararg samples: Int) = ByteArray(samples.size * 2) { (samples[it / 2] shr (it % 2 * 8)).toByte() }

    private fun take(vararg music: Int): List<Int> {
        val buffer = pcm(*music)
        spoken.mixInto(buffer, buffer.size)
        return List(music.size) { (buffer[it * 2].toInt() and 0xFF) or (buffer[it * 2 + 1].toInt() shl 8) }
    }

    @Test
    fun speaksOnBothSidesAcrossPiecesOfAnyLength() {
        spoken.add(pcm(100, 200, 300), 6, 0)
        spoken.add(pcm(400, 500, 999), 4, 0) // the last one is not part of it
        assertEquals(listOf(101, 98, 201, 198), take(1, -2, 1, -2))
        assertTrue(spoken.isWaiting(0))
        assertEquals(listOf(300, 300, 400, 400, 500, 500, 7, 8), take(0, 0, 0, 0, 0, 0, 7, 8))
        assertEquals(listOf(7, 8), take(7, 8))
        assertFalse(spoken.isWaiting(0))
    }

    @Test
    fun staysWithinTheLoudestPossible() {
        spoken.add(pcm(30_000, -30_000), 4, 0)
        assertEquals(listOf(32_767, 29_000, -31_000, -32_768), take(20_000, -1_000, -1_000, -20_000))
    }

    @Test
    fun forgetsWhatIsOutOfDateButKeepsTheRest() {
        spoken.add(pcm(1, 1), 4, 0)
        spoken.add(pcm(5), 2, 2_000)
        assertTrue(spoken.isWaiting(3_500))
        assertEquals(listOf(5, 5), take(0, 0))
        spoken.add(pcm(9), 2, 4_000)
        assertFalse(spoken.isWaiting(8_000))
        spoken.add(pcm(9), 2, 9_000)
        spoken.clear()
        assertFalse(spoken.isWaiting(9_000))
    }
}
