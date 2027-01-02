package dev.carplaysender.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessTest {
    private fun measure(samples: ShortArray) = Loudness().apply { samples.toList().chunked(960).forEach { add(it.toShortArray(), it.size) } }

    @Test
    fun tellsSoundFromSilence() {
        assertFalse(Loudness().heard)
        assertEquals("no sound arrived", Loudness().describe())
        assertFalse(measure(ShortArray(48_000)).heard)
        assertFalse("hiss", measure(ShortArray(48_000) { if (it % 2 == 0) 20 else -20 }).heard)
        assertTrue(measure(Loudness.beeps(1, 48_000)).heard)
    }

    @Test
    fun aClickIsNotSpeech() {
        assertFalse(measure(ShortArray(48_000) { if (it in 1_000..1_500) 9_000 else 0 }).heard)
    }

    @Test
    fun makesAsManyBeepsAsAsked() {
        for (times in 1..3) {
            val loud = Loudness.beeps(times, 48_000).toList().chunked(480).map { piece -> piece.any { it > 4_000 } }
            assertEquals(times, (listOf(false) + loud).zipWithNext().count { (before, now) -> now && !before })
        }
    }
}
