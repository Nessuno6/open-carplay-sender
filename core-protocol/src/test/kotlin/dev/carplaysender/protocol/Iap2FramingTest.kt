package dev.carplaysender.protocol

import dev.carplaysender.protocol.iap2.Iap2Constants
import dev.carplaysender.protocol.iap2.Iap2ControlMessage
import dev.carplaysender.protocol.iap2.Iap2LinkPacket
import dev.carplaysender.protocol.iap2.Iap2Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Iap2FramingTest {

    @Test
    fun `SYN link packet encodes and decodes with valid modulo-256 checksums`() {
        val syn = Iap2LinkPacket.buildSyn(seqNum = 99)
        val raw = syn.encode()

        assertTrue(Iap2LinkPacket.verifyChecksum(raw, 0, 9))
        val decoded = Iap2LinkPacket.decode(raw)
        assertEquals(syn, decoded)
        assertTrue(decoded.isSyn)
        assertEquals(99, decoded.seqNum)
    }

    @Test
    fun `corrupted payload checksum fails decode`() {
        val syn = Iap2LinkPacket.buildSyn(seqNum = 10)
        val raw = syn.encode()
        raw[raw.lastIndex] = (raw[raw.lastIndex].toInt() xor 0x01).toByte()

        assertThrows(IllegalArgumentException::class.java) {
            Iap2LinkPacket.decode(raw)
        }
    }

    @Test
    fun `Control Session Message round-trips WiFi credentials inside iAP2 link packet`() {
        val csm = Iap2ControlMessage(
            messageId = Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG,
            params = listOf(
                Iap2Param(Iap2Constants.WIFI_CONFIG_PARAM_SSID, "CarPlay-5GHz\u0000".toByteArray()),
                Iap2Param(Iap2Constants.WIFI_CONFIG_PARAM_PASSPHRASE, "s3cr3tPass\u0000".toByteArray())
            )
        )
        val linkPacket = Iap2LinkPacket(
            controlFlags = Iap2Constants.CTRL_ACK,
            seqNum = 100,
            ackNum = 1,
            sessionId = 1,
            payload = csm.encode()
        )

        val decodedLink = Iap2LinkPacket.decode(linkPacket.encode())
        val decodedCsm = Iap2ControlMessage.decode(decodedLink.payload)
        assertEquals(Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG, decodedCsm.messageId)
        assertEquals("CarPlay-5GHz", decodedCsm.param(Iap2Constants.WIFI_CONFIG_PARAM_SSID)?.asUtf8String())
        assertEquals("s3cr3tPass", decodedCsm.param(Iap2Constants.WIFI_CONFIG_PARAM_PASSPHRASE)?.asUtf8String())
    }

    @Test
    fun `message ids match the public iAP2 catalogues`() {
        val request = Iap2ControlMessage(Iap2Constants.MSG_REQUEST_ACCESSORY_WIFI_CONFIG).encode()
        assertEquals(listOf(0x40, 0x40, 0x00, 0x06, 0x57, 0x02), request.map { it.toInt() and 0xFF })
        assertEquals(0x5703, Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG)
        assertEquals(0x4E03, Iap2Constants.MSG_START_BT_CONNECTION_UPDATES)
        assertEquals(0x4E04, Iap2Constants.MSG_BT_CONNECTION_UPDATE)
    }

    @Test
    fun `concatenated control messages are all decoded`() {
        val a = Iap2ControlMessage(Iap2Constants.MSG_AUTH_SUCCEEDED)
        val b = Iap2ControlMessage(Iap2Constants.MSG_START_IDENTIFICATION)
        val joined = a.encode() + b.encode()
        assertEquals(listOf(a, b), Iap2ControlMessage.decodeAll(joined))
        assertThrows(IllegalArgumentException::class.java) { Iap2ControlMessage.decode(joined) }
        assertThrows(IllegalArgumentException::class.java) { Iap2ControlMessage.decodeAll(joined.copyOf(joined.size - 1)) }
    }

    @Test
    fun `payloads that overflow the 16-bit length field are refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            Iap2LinkPacket(Iap2Constants.CTRL_ACK, 1, 1, 1, ByteArray(65526)).encode()
        }
        assertThrows(IllegalArgumentException::class.java) {
            Iap2ControlMessage(1, listOf(Iap2Param(0, ByteArray(65532)))).encode()
        }
    }
}
