package dev.carplaysender.protocol

import dev.carplaysender.protocol.net.BlockingStreamTransport
import dev.carplaysender.protocol.net.DialPatience
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class DialPatienceTest {
    private val patience = DialPatience(usualMs = 10, patientMs = 1_000, most = 3)

    /** One connection on which the car says [bytes] and then hangs up. */
    private fun connect(dialled: Boolean, vararg bytes: Byte) = runBlocking {
        val car = patience.watch(BlockingStreamTransport(ByteArrayInputStream(bytes), ByteArrayOutputStream()) { }, dialled)
        val buffer = ByteArray(16)
        while (car.read(buffer, 0, buffer.size) > 0) Unit
    }

    @Test
    fun `a car that hangs up without a word is called rarely after three calls`() {
        assertEquals(10, patience.nextDelayMs())
        repeat(2) {
            connect(dialled = true)
            assertEquals(10, patience.nextDelayMs())
        }
        connect(dialled = true)
        assertEquals(1_000, patience.nextDelayMs())
        assertTrue(patience.isPatient)
        connect(dialled = true)
        assertEquals(1_000, patience.nextDelayMs())
    }

    @Test
    fun `waiting without a call in between does not count`() {
        connect(dialled = true)
        repeat(5) { assertEquals(10, patience.nextDelayMs()) }
    }

    @Test
    fun `a car that answers, or connects by itself, is called as usual again`() {
        repeat(3) { connect(dialled = true); patience.nextDelayMs() }
        connect(dialled = true, -1, 0x55)
        assertEquals(10, patience.nextDelayMs())

        repeat(3) { connect(dialled = true); patience.nextDelayMs() }
        connect(dialled = false)
        assertEquals(10, patience.nextDelayMs())
        assertFalse(patience.isPatient)
    }
}
