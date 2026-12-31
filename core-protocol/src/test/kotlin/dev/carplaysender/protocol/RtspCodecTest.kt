package dev.carplaysender.protocol

import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.rtsp.CarPlayVideoHeader
import dev.carplaysender.protocol.rtsp.RtspParser
import dev.carplaysender.protocol.rtsp.RtspRequest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RtspCodecTest {

    @Test
    fun `RTSP response parser handles binary plist bodies and partial buffers`() {
        val plist = PlistValue.PDict(mapOf("status" to PlistValue.PInt(0), "model" to PlistValue.PString("AllPlay")))
        val body = BplistEncoder.encode(plist)
        val header = "RTSP/1.0 200 OK\r\nCSeq: 7\r\nContent-Type: application/x-apple-binary-plist\r\nContent-Length: ${body.size}\r\n\r\n"
            .toByteArray()
        val full = header + body

        // Truncated buffer returns null
        assertNull(RtspParser.parseResponse(full, full.size - 5))

        val parsed = RtspParser.parseResponse(full)
        assertNotNull(parsed)
        val (resp, consumed) = parsed!!
        assertEquals(full.size, consumed)
        assertEquals(200, resp.statusCode)
        assertEquals(7, resp.cSeq)
        assertEquals(plist, resp.bodyAsPlist())
    }

    @Test
    fun `RTSP request builder attaches Content-Length and CSeq`() {
        val req = RtspRequest.withBplist("SETUP", "rtsp://192.168.1.1/1", 2, PlistValue.PDict(emptyMap()))
        val text = String(req.encode())
        assert(text.startsWith("SETUP rtsp://192.168.1.1/1 RTSP/1.0\r\nCSeq: 2\r\n"))
        assert(text.contains("Content-Type: application/x-apple-binary-plist\r\n"))
    }

    @Test
    fun `CarPlay 128-byte video header and AnnexB to AVCC conversion`() {
        val hdr = CarPlayVideoHeader(payloadSize = 4096, opcode = CarPlayVideoHeader.OPCODE_VIDEO_FRAME, timestamp = 123456789L)
        val decoded = CarPlayVideoHeader.decode(hdr.encode())
        assertEquals(hdr, decoded)

        val annexB = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0x00, 0x1E, // SPS (4 bytes)
            0x00, 0x00, 0x01, 0x68, 0xCE.toByte(), 0x3C     // PPS (3 bytes)
        )
        val avcc = CarPlayVideoHeader.annexBToAvcc(annexB)
        assertArrayEquals(
            byteArrayOf(
                0x00, 0x00, 0x00, 0x04, 0x67, 0x42, 0x00, 0x1E,
                0x00, 0x00, 0x00, 0x03, 0x68, 0xCE.toByte(), 0x3C
            ),
            avcc
        )
    }

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `AnnexB padding zeros and empty units are dropped`() {
        assertArrayEquals(
            hex("000000046742001E0000000468CE3C80"),
            CarPlayVideoHeader.annexBToAvcc(hex("000000016742001E000000000168CE3C800000"))
        )
        assertArrayEquals(hex("0000000265AA"), CarPlayVideoHeader.annexBToAvcc(hex("0000000100000165AA")))
    }

    @Test
    fun `avcC carries the chroma and bit depth extension for High profiles only`() {
        val pps = hex("68EE3C80")
        fun tail(sps: String) = CarPlayVideoHeader.buildAvcC(hex(sps), pps).drop(6 + 2 + sps.length / 2 + 3 + pps.size)
        assertEquals(emptyList<Byte>(), tail("6742001E"))
        assertEquals(hex("FDF8F800").toList(), tail("6764001FACD9405005BB011000000300100000030320F1831960"))
        assertEquals(hex("FDFAFA00").toList(), tail("676E001FA6C0")) // High 10: 4:2:0, 10-bit
    }
}
