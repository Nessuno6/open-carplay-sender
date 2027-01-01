package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.crypto.SessionKeys
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import kotlin.random.Random

class MicrophoneOpenerTest {
    private val secret = ByteArray(32) { (it * 7).toByte() }
    private val said = mutableListOf<String>()
    private val random = Random(5)
    private fun opener(earlier: List<Long> = emptyList()) = MicrophoneOpener(secret, 42, earlier) { said += it }

    /** Like the Mini's: an arbitrary first sequence, and a timestamp and source of zero. */
    private fun header(sequence: Int) = ByteBuffer.allocate(12).put(0x80.toByte()).put(100).putShort(sequence.toShort()).putInt(0).putInt(0).array()
    private fun counter(value: Long) = ByteArray(8) { (value shr (8 * it)).toByte() }
    /** Speech in Opus at 24 kHz: 20 ms, mono, one frame. */
    private fun opus(size: Int) = byteArrayOf(0x68) + random.nextBytes(size)

    @Test
    fun `the usual way opens at once`() {
        val opener = opener()
        val wire = AudioPacketCodec.seal(SessionKeys.mediaInput(secret, 42), 100, 7229, 0, 0, 0, byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), opener.open(wire, wire.size)!!.payload)
        assertTrue(said.isEmpty())
        wire[14] = (wire[14] + 1).toByte()
        assertNull(opener.open(wire, wire.size), "damaged")
        assertTrue(said.isEmpty(), "and no reason to look for another way")
    }

    @Test
    fun `other keys, signatures and nonces are found, and then kept`() {
        fun seal(key: ByteArray, nonce: ByteArray, signed: ByteArray, text: ByteArray, tail: ByteArray, sequence: Int) =
            header(sequence) + CryptoPrimitives.chacha20Poly1305Encrypt(key, nonce, text, signed) + tail

        // The key of the stream before, which played on the same channel.
        val earlier = opener(listOf(41))
        val first = AudioPacketCodec.seal(SessionKeys.mediaInput(secret, 41), 100, 1, 0, 0, 0, byteArrayOf(4))
        assertArrayEquals(byteArrayOf(4), earlier.open(first, first.size)!!.payload)
        assertTrue(said.single().contains("earlier stream 1"), said.toString())

        // The whole header signed, and no number at the end: the sequence is the nonce.
        val bySequence = opener()
        for (i in 0..2) {
            val nonce = ByteArray(4) + counter(7229L + i)
            val wire = seal(SessionKeys.mediaInput(secret, 42), nonce, header(7229 + i), byteArrayOf(i.toByte()), ByteArray(0), 7229 + i)
            assertArrayEquals(byteArrayOf(i.toByte()), bySequence.open(wire, wire.size)!!.payload)
        }
        assertEquals(2, said.size, "said once each")
    }

    @Test
    fun `sound that is not encrypted is recognised`() {
        val opener = opener()
        val packets = (0 until 12).map { opus(40 + it) }
        val opened = packets.mapIndexed { i, sound -> (header(7229 + i) + sound).let { opener.open(it, it.size)?.payload } }
        assertNull(opened[0], "one packet proves nothing")
        assertNotNull(opened[5])
        for (i in 5 until 12) assertArrayEquals(packets[i], opened[i])
        assertEquals(listOf("The car's microphone is not encrypted"), said)
    }

    @Test
    fun `what cannot be read is described, and never played`() {
        val opener = opener()
        for (i in 0 until 40) {
            // Begins like Opus, but the number at the end tells that it is encrypted.
            val wire = header(100 + i) + opus(40) + counter(i.toLong())
            assertNull(opener.open(wire, wire.size))
        }
        assertEquals("25 unreadable microphone packets: 61 to 61 B, header 12 B, 24 in order, 24 count up at the end, 25 begin like Opus, last timestamp 0", said.single())
        assertNull(opener.open(ByteArray(5), 5))
    }
}
