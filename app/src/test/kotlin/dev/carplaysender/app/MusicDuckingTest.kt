package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicDuckingTest {
    private val ducking = MusicDucking(sampleRate = 1_000, channels = 2)

    /** The loudness of 20 ms of music: left at 10000 and right at -10000. Checks that both stay alike. */
    private fun music(now: Long): List<Int> {
        val pcm = ByteArray(20 * 4)
        for (i in 0 until 40) (if (i % 2 == 0) 10_000 else -10_000).let { pcm[i * 2] = it.toByte(); pcm[i * 2 + 1] = (it shr 8).toByte() }
        ducking.apply(pcm, pcm.size, now)
        val samples = List(40) { (pcm[it * 2].toInt() and 0xFF) or (pcm[it * 2 + 1].toInt() shl 8) }
        for (i in 0 until 20) assertEquals(samples[i * 2], -samples[i * 2 + 1])
        return List(20) { samples[it * 2] }
    }

    private fun play(from: Long, to: Long, speaks: Boolean) = (from until to step 20).flatMap { ducking.onPrompt(it, speaks); music(it) }

    @Test
    fun lowersTheMusicWhileNavigationSpeaksAndBringsItBack() {
        assertTrue(play(0, 1_000, false).all { it == 10_000 })
        val during = play(1_000, 3_000, true)
        assertEquals(2_500, during.last())
        assertTrue("no jump", during.zipWithNext().all { (a, b) -> a - b in 0..60 })
        assertTrue("stays low between two sentences", play(3_000, 3_600, false).all { it == 2_500 })
        play(3_600, 4_000, true)
        val after = play(4_000, 6_000, false)
        assertTrue("no jump", after.zipWithNext().all { (a, b) -> b - a in 0..20 })
        assertEquals(10_000, after.last())
    }

    @Test
    fun ignoresAClickSuchAsAKey() {
        play(0, 100, true)
        assertTrue(play(100, 400, false).all { it == 10_000 })
        play(400, 500, true)
        assertTrue(play(500, 2_000, false).all { it == 10_000 })
    }
}
