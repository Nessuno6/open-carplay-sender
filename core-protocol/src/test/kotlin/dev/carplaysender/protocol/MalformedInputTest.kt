package dev.carplaysender.protocol

import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.crypto.PairVerifySession
import dev.carplaysender.protocol.crypto.Tlv8
import dev.carplaysender.protocol.hid.HidReportParser
import dev.carplaysender.protocol.rtsp.RtspParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.time.Duration

/** Bytes from the head unit are untrusted: bad input must fail fast with IllegalArgumentException. */
class MalformedInputTest {

    /** Assembles a bplist from raw object bytes, using 1-byte refs and 2-byte offsets. */
    private fun rawBplist(vararg objects: ByteArray): ByteArray {
        var body = "bplist00".toByteArray()
        val offsets = objects.map { o -> body.size.also { body += o } }
        val table = body.size.toLong()
        offsets.forEach { body += byteArrayOf((it ushr 8).toByte(), it.toByte()) }
        return body + ByteBuffer.allocate(32).put(ByteArray(6)).put(2).put(1)
            .putLong(objects.size.toLong()).putLong(0).putLong(table).array()
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `bplist 16-byte integer carrying an unsigned 64-bit value decodes`() {
        val wide = rawBplist(bytes(0x14, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x12, 0x34))
        assertEquals(PlistValue.PInt(0x1234), BplistDecoder.decode(wide))
    }

    @Test
    fun `bplist lengths beyond the buffer are rejected`() {
        // Data, ASCII, UTF-16, array and dict, each claiming 0x7FFFFFFF elements; then a negative 32-bit length
        for (marker in listOf(0x4F, 0x5F, 0x6F, 0xAF, 0xDF)) {
            for (top in listOf(0x7F, 0xFF)) {
                val evil = rawBplist(bytes(marker, 0x12, top, 0xFF, 0xFF, 0xFF))
                assertThrows(IllegalArgumentException::class.java, { BplistDecoder.decode(evil) }, "marker $marker/$top")
            }
        }
    }

    @Test
    fun `bplist with shared nested arrays cannot expand exponentially`() {
        // 40 levels, each an array holding the next level twice: 2^40 nodes when expanded naively
        val levels = Array(41) { i -> if (i < 40) bytes(0xA2, i + 1, i + 1) else bytes(0x09) }
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertThrows(IllegalArgumentException::class.java) { BplistDecoder.decode(rawBplist(*levels)) }
        }
    }

    @Test
    fun `bplist self-referencing array is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { BplistDecoder.decode(rawBplist(bytes(0xA1, 0))) }
    }

    @Test
    fun `every truncation of a valid bplist is rejected cleanly`() {
        val good = BplistEncoder.encode(PlistValue.PDict(mapOf("k" to PlistValue.PData(ByteArray(40)))))
        for (n in 0 until good.size) {
            assertThrows(IllegalArgumentException::class.java, { BplistDecoder.decode(good.copyOf(n)) }, "length $n")
        }
    }

    @Test
    fun `RTSP negative or non-numeric Content-Length is rejected`() {
        for (v in listOf("-5", "abc", "99999999999")) {
            val msg = "RTSP/1.0 200 OK\r\nCSeq: 1\r\nContent-Length: $v\r\n\r\n".toByteArray()
            assertThrows(IllegalArgumentException::class.java, { RtspParser.parseResponse(msg) }, v)
        }
    }

    @Test
    fun `truncated or oversized HID descriptors are rejected`() {
        for (d in listOf(bytes(0x26, 0xFF), bytes(0xFE), bytes(0xFE, 0x10, 0x01),
            bytes(0x05, 0x0D, 0x09, 0x42, 0x75, 0x08, 0x97, 0xFF, 0xFF, 0xFF, 0x7F, 0x81, 0x02))) {
            assertTimeoutPreemptively(Duration.ofSeconds(5)) {
                assertThrows(IllegalArgumentException::class.java, { HidReportParser.parseDescriptor(d) }, d.contentToString())
            }
        }
    }

    @Test
    fun `Pair-Verify refuses to be configured to verify without a known accessory key`() {
        assertThrows(IllegalArgumentException::class.java) {
            PairVerifySession("id", CryptoPrimitives.generateEd25519KeyPair(), verifyAccessorySignature = true)
        }
    }

    @Test
    fun `bplist with a 3-byte offset table decodes`() {
        val plist = "bplist00".toByteArray() + bytes(0x09, 0, 0, 8) +
            ByteBuffer.allocate(32).put(ByteArray(6)).put(3).put(1).putLong(1).putLong(0).putLong(9).array()
        assertEquals(PlistValue.PBool(true), BplistDecoder.decode(plist))
    }

    @Test
    fun `bplist offset table position near Long MAX does not wrap around`() {
        val plist = rawBplist(bytes(0x09))
        ByteBuffer.wrap(plist).putLong(plist.size - 8, Long.MAX_VALUE)
        assertThrows(IllegalArgumentException::class.java) { BplistDecoder.decode(plist) }
    }

    @Test
    fun `bplist cannot multiply one large blob through shared references`() {
        val blob = bytes(0x4F, 0x12, 0x00, 0x00, 0xC0, 0x00) + ByteArray(0xC000)
        val refs = bytes(0xAF, 0x11, 0x3A, 0x98) + ByteArray(15_000) { 1 }
        assertThrows(IllegalArgumentException::class.java) { BplistDecoder.decode(rawBplist(refs, blob)) }
    }

    @Test
    fun `RTSP header without an end is refused once it exceeds the limit`() {
        assertThrows(IllegalArgumentException::class.java) {
            RtspParser.parseResponse(ByteArray(RtspParser.MAX_HEADER_BYTES) { 'a'.code.toByte() })
        }
    }

    @Test
    fun `many small HID items cannot each expand a large usage range`() {
        val item = bytes(0x1A, 0, 0, 0x2A, 0xFF, 0x2F, 0x81, 0)
        val d = bytes(0x75, 1, 0x95, 1) + ByteArray(item.size * 20_000) { item[it % item.size] }
        assertThrows(IllegalArgumentException::class.java) { HidReportParser.parseDescriptor(d) }
    }

    @Test
    fun `TLV8 separate items with the same tag are not merged`() {
        assertThrows(IllegalArgumentException::class.java) { Tlv8.decode(bytes(1, 1, 0x41, 0xFF, 0, 1, 1, 0x42)) }
    }

    @Test
    fun `tampered or truncated AEAD input is rejected`() {
        val key = ByteArray(32)
        val nonce = CryptoPrimitives.hapCounterNonce(0)
        val sealed = CryptoPrimitives.chacha20Poly1305Encrypt(key, nonce, ByteArray(20))
        sealed[3] = (sealed[3].toInt() xor 1).toByte()
        for (bad in listOf(sealed, ByteArray(5))) {
            assertThrows(IllegalArgumentException::class.java) { CryptoPrimitives.chacha20Poly1305Decrypt(key, nonce, bad) }
        }
    }

    @Test
    fun `Pair-Verify checks a supplied accessory key and yields no keys after a bad signature`() {
        val session = PairVerifySession(
            "id", CryptoPrimitives.generateEd25519KeyPair(),
            knownAccessoryEd25519Pub = CryptoPrimitives.generateEd25519KeyPair().publicKey
        )
        val clientPub = Tlv8.decode(session.buildM1())[Tlv8.TAG_PUBLIC_KEY]!!
        val eph = CryptoPrimitives.generateX25519KeyPair()
        val key = CryptoPrimitives.hkdfSha512(
            CryptoPrimitives.x25519SharedSecret(eph.privateKey, clientPub),
            "Pair-Verify-Encrypt-Salt".toByteArray(), "Pair-Verify-Encrypt-Info".toByteArray(), 32
        )
        val sub = Tlv8.encode(listOf(Tlv8.TAG_IDENTIFIER to bytes(1), Tlv8.TAG_SIGNATURE to ByteArray(64)))
        val m2 = Tlv8.encode(listOf(
            Tlv8.TAG_STATE to bytes(2), Tlv8.TAG_PUBLIC_KEY to eph.publicKey,
            Tlv8.TAG_ENCRYPTED_DATA to CryptoPrimitives.chacha20Poly1305Encrypt(key, CryptoPrimitives.hapLabelNonce("PV-Msg02"), sub)
        ))
        assertThrows(IllegalArgumentException::class.java) { session.processM2AndBuildM3(m2) }
        assertThrows(IllegalArgumentException::class.java) { session.finishM4(bytes(6, 1, 4)) }
    }
}
