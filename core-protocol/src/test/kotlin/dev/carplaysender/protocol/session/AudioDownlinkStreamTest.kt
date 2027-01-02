package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.DatagramTransport
import dev.carplaysender.protocol.api.ReceivedDatagram
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException

class AudioDownlinkStreamTest {
    @Test
    fun `a packet the network refuses costs that sound and not the session`() = runBlocking {
        var calls = 0
        val network = object : DatagramTransport {
            override val localPort = 1
            override suspend fun send(host: String, port: Int, payload: ByteArray) { if (++calls == 2) throw IOException("ENOBUFS") }
            override suspend fun receive(buffer: ByteArray): ReceivedDatagram = awaitCancellation()
            override fun close() = Unit
        }
        val stream = AudioDownlinkStream(network, "127.0.0.1", 2, null, ByteArray(32), 102, AudioFormatSpec.OPUS_48K_MONO, 1, MediaClock())
        val running = launch { stream.run() } // a failure would end this whole test, as it ended the session
        repeat(3) { stream.submitFrame(byteArrayOf(1, 2, 3)) ; delay(20) }
        withTimeout(5_000) { while (calls < 3) delay(5) }
        assertEquals(2L to 1L, stream.sentPackets to stream.lostPackets)
        stream.close()
        withTimeout(5_000) { running.join() }
    }
}
