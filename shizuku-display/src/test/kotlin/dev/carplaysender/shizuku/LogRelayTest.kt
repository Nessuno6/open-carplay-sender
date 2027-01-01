package dev.carplaysender.shizuku

import org.junit.Assert.assertEquals
import org.junit.Test

class LogRelayTest {
    private var clock = 0L
    private val relay = LogRelay { clock }
    private val received = mutableListOf<String>()
    private val sink = { _: Long, text: String -> received += text }

    @Test
    fun linesWaitForASinkAndArriveOnce() {
        relay.add("a")
        clock = 5
        relay.add("b")
        val times = mutableListOf<Long>()
        relay.attach { time, text -> times += time; received += text }
        assertEquals(listOf("a", "b"), received)
        assertEquals(listOf(0L, 5L), times)

        relay.attach(sink) // the app reconnects
        relay.add("c")
        assertEquals(listOf("a", "b", "c"), received)
    }

    @Test
    fun keepsLinesWhenTheSinkDies() {
        relay.attach { _, _ -> throw IllegalStateException("dead") }
        relay.add("a")
        relay.add("b")
        relay.attach(sink)
        assertEquals(listOf("a", "b"), received)
    }

    @Test
    fun dropsTheOldestWaitingLines() {
        repeat(LogRelay.MAX_WAITING + 3) { relay.add("line $it") }
        relay.attach(sink)
        assertEquals(LogRelay.MAX_WAITING, received.size)
        assertEquals("line 3", received.first())
    }

    @Test
    fun countsRepeatsInsteadOfSendingThem() {
        relay.attach(sink)
        repeat(50) { relay.add("inject failed") }
        relay.add("other")
        assertEquals(listOf("inject failed", "(previous line repeated 49 more times)", "other"), received)
    }

    @Test
    fun aLastingRepeatIsSentAgainAfterAWhile() {
        relay.attach(sink)
        relay.add("x")
        relay.add("x")
        clock = LogRelay.REPEAT_WINDOW_MS
        relay.add("x")
        assertEquals(listOf("x", "(previous line repeated 1 more times)", "x"), received)
    }
}
