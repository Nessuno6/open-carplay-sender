package dev.carplaysender.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackProgressTest {
    @Test
    fun `the position moves on between reports and stops at the end`() {
        val playing = TrackProgress(reportedMs = 10_000, reportedAtMs = 500_000, speed = 1f, durationMs = 60_000)
        assertEquals(10_000, playing.positionAt(500_000))
        assertEquals(15_000, playing.positionAt(505_000))
        assertEquals(60_000, playing.positionAt(900_000))
        assertEquals("a podcast at double speed", 20_000, playing.copy(speed = 2f).positionAt(505_000))
    }

    @Test
    fun `the position stands still while paused`() {
        assertEquals(10_000, TrackProgress(10_000, 500_000, speed = 0f, durationMs = 60_000).positionAt(900_000))
    }

    @Test
    fun `times look like in a music app`() {
        assertEquals("0:00", trackTime(0))
        assertEquals("3:07", trackTime(187_900))
        assertEquals("1:02:09", trackTime(3_729_000))
    }
}
