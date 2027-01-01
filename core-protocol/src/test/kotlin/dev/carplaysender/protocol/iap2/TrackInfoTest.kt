package dev.carplaysender.protocol.iap2

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackInfoTest {
    private val second = 1_000_000_000L
    private val song = TrackInfo("Title", "Artist", "Album", 200_000, playing = true, positionMs = 10_000, measuredAtNanos = 0, speed = 1f, appName = "Player")

    @Test
    fun `the same song played on says nothing new`() {
        assertTrue(song.copy(positionMs = 15_200, measuredAtNanos = 5 * second).follows(song))
        val paused = song.copy(playing = false)
        assertTrue(paused.copy(measuredAtNanos = 60 * second).follows(paused))
    }

    @Test
    fun `a jump, a pause and another song are new`() {
        assertFalse(song.copy(positionMs = 60_000, measuredAtNanos = 5 * second).follows(song))
        assertFalse(song.copy(positionMs = 10_000, measuredAtNanos = 5 * second).follows(song))
        assertFalse(song.copy(playing = false).follows(song))
        assertFalse(song.copy(title = "Other").follows(song))
    }
}
