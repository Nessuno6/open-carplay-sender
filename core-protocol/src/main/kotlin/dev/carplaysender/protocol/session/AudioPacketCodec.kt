package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.crypto.CryptoPrimitives
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decrypted CarPlay UDP audio RTP packet. */
data class OpenedAudioPacket(
    val payloadType: Int,
    val sequence: Int,
    val timestamp: Int,
    val ssrc: Int,
    val counter: Long,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is OpenedAudioPacket &&
            payloadType == other.payloadType &&
            sequence == other.sequence &&
            timestamp == other.timestamp &&
            ssrc == other.ssrc &&
            counter == other.counter &&
            payload.contentEquals(other.payload))

    override fun hashCode(): Int {
        var r = payloadType
        r = 31 * r + sequence
        r = 31 * r + timestamp
        r = 31 * r + ssrc
        r = 31 * r + counter.hashCode()
        r = 31 * r + payload.contentHashCode()
        return r
    }
}

/**
 * Seals and opens CarPlay real-time UDP audio datagrams (types 100, 101 and 102).
 *
 * Wire format:
 * - Bytes 0..11: 12-byte RTP header in clear (V=2, PT, u16 BE seq, u32 BE timestamp, u32 BE SSRC)
 * - Bytes 12..(len-24): ChaCha20 ciphertext of the bare codec frame
 * - Bytes (len-24)..(len-8): 16-byte Poly1305 tag (AAD = RTP header bytes 4..11 ONLY)
 * - Bytes (len-8)..len: 8-byte little-endian packet counter (nonce = 4 zero bytes + these 8 bytes)
 *
 * Received packets may have contributing sources or a header extension after the 12 bytes, as RTP allows.
 */
object AudioPacketCodec {
    const val RTP_HEADER_BYTES = 12
    const val TAG_BYTES = 16
    const val COUNTER_BYTES = 8
    const val OVERHEAD_BYTES = RTP_HEADER_BYTES + TAG_BYTES + COUNTER_BYTES // 36 bytes
    const val MAX_DATAGRAM_BYTES = 4096

    fun seal(
        key32: ByteArray,
        payloadType: Int,
        sequence: Int,
        timestamp: Int,
        ssrc: Int,
        counter: Long,
        payload: ByteArray,
        offset: Int = 0,
        length: Int = payload.size - offset
    ): ByteArray {
        require(offset >= 0 && length >= 0 && offset + length <= payload.size) { "Invalid payload slice" }
        val header = ByteBuffer.allocate(RTP_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
            .put(0x80.toByte())
            .put((payloadType and 0x7F).toByte())
            .putShort((sequence and 0xFFFF).toShort())
            .putInt(timestamp)
            .putInt(ssrc)
            .array()

        val aad = header.copyOfRange(4, RTP_HEADER_BYTES)
        val nonce = CryptoPrimitives.hapCounterNonce(counter)
        val plain = if (offset == 0 && length == payload.size) payload else payload.copyOfRange(offset, offset + length)
        val sealed = CryptoPrimitives.chacha20Poly1305Encrypt(key32, nonce, plain, aad)

        val out = ByteArray(RTP_HEADER_BYTES + sealed.size + COUNTER_BYTES)
        System.arraycopy(header, 0, out, 0, RTP_HEADER_BYTES)
        System.arraycopy(sealed, 0, out, RTP_HEADER_BYTES, sealed.size)
        System.arraycopy(nonce, 4, out, RTP_HEADER_BYTES + sealed.size, COUNTER_BYTES)
        return out
    }

    /** Throws [IllegalArgumentException] if the datagram is too short or fails authentication. */
    fun open(key32: ByteArray, packet: ByteArray, length: Int = packet.size): OpenedAudioPacket {
        require(length >= OVERHEAD_BYTES && length <= packet.size) {
            "Audio packet too short: $length bytes (min $OVERHEAD_BYTES)"
        }
        val header = ByteBuffer.wrap(packet, 0, RTP_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        val flags = header.get().toInt()
        val payloadType = header.get().toInt() and 0x7F
        val sequence = header.short.toInt() and 0xFFFF
        val timestamp = header.int
        val ssrc = header.int

        val counterOffset = length - COUNTER_BYTES
        val nonce = ByteArray(12)
        System.arraycopy(packet, counterOffset, nonce, 4, COUNTER_BYTES)
        val counter = ByteBuffer.wrap(packet, counterOffset, COUNTER_BYTES).order(ByteOrder.LITTLE_ENDIAN).long

        var start = RTP_HEADER_BYTES + (flags and 0x0F) * 4
        if (flags and 0x10 != 0 && start + 4 <= counterOffset) {
            val words = ((packet[start + 2].toInt() and 0xFF) shl 8) or (packet[start + 3].toInt() and 0xFF)
            start += 4 + words * 4
        }
        require(start + TAG_BYTES <= counterOffset) { "Audio packet header too long" }
        val aad = packet.copyOfRange(4, RTP_HEADER_BYTES)
        val ciphertextWithTag = packet.copyOfRange(start, counterOffset)
        val plaintext = CryptoPrimitives.chacha20Poly1305Decrypt(key32, nonce, ciphertextWithTag, aad)
        return OpenedAudioPacket(payloadType, sequence, timestamp, ssrc, counter, plaintext)
    }

    /** Swaps every adjacent byte pair for 16-bit PCM little-endian <-> big-endian conversion. */
    fun swapEndian16(src: ByteArray, offset: Int = 0, length: Int = src.size - offset): ByteArray {
        require(length >= 0 && (length and 1) == 0 && offset >= 0 && offset + length <= src.size) {
            "16-bit PCM length must be even and in bounds"
        }
        val out = ByteArray(length)
        var i = 0
        while (i < length) {
            out[i] = src[offset + i + 1]
            out[i + 1] = src[offset + i]
            i += 2
        }
        return out
    }

    /** Builds a 20-byte AirPlay RTCP timing sync packet (0x80/0x90 0xD4) for the audio control port. */
    fun buildTimingSync(first: Boolean, sequence: Int, rtpTime: Int, ntpTime: Long, nextRtpTime: Int): ByteArray =
        ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
            .put((if (first) 0x90 else 0x80).toByte())
            .put(0xD4.toByte())
            .putShort((sequence and 0xFFFF).toShort())
            .putInt(rtpTime)
            .putLong(ntpTime)
            .putInt(nextRtpTime)
            .array()
}
