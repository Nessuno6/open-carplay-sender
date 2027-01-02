package dev.carplaysender.transport

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class FrameGuardTest {
    private val events = mutableListOf<String>()

    private fun run(closed: Boolean, frame: () -> Unit) =
        handOver({ closed }, { events += "error ${it.message}" }, { events += "released"; if (closed) throw IllegalStateException("gone") }, frame)

    @Test
    fun givesTheBufferBackAfterASentFrame() {
        run(closed = false) { events += "sent" }
        assertEquals(listOf("sent", "released"), events)
    }

    @Test
    fun reportsAnyFailureAndStillGivesTheBufferBack() {
        run(closed = false) { throw IOException("no data") }
        run(closed = false) { throw IllegalStateException("codec died") }
        assertEquals(listOf("error no data", "released", "error codec died", "released"), events)
    }

    @Test
    fun saysNothingOnceTheEncoderIsClosed() {
        run(closed = true) { throw IllegalStateException("closed") }
        assertEquals(listOf("released"), events)
    }
}
