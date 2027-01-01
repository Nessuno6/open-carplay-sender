package dev.carplaysender.app

import dev.carplaysender.protocol.api.ProtocolLogEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentLogTest {
    private fun line(text: String) = ProtocolLogEntry(0, "TEST", ProtocolLogEntry.Direction.INTERNAL, text)

    @Test
    fun linesKeepTheirNumbersWhenOldOnesGo() {
        val log = ('a'..'e').fold(RecentLog()) { log, c -> log.add(line(c.toString()), most = 3) }
        assertEquals(listOf("c", "d", "e"), log.entries.map { it.summary })
        assertEquals("e", log.fromNewest(0).summary)
        assertEquals(listOf(4L, 3L, 2L), (0..2).map(log::numberFromNewest))
    }

    @Test
    fun numbersAreNotUsedAgainAfterClearing() {
        val log = RecentLog(listOf(line("a"), line("b"))).cleared().add(line("c"), most = 3)
        assertEquals(listOf("c"), log.entries.map { it.summary })
        assertEquals(2L, log.numberFromNewest(0))
    }
}
