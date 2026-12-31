package dev.carplaysender.protocol

import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.crypto.Tlv8
import dev.carplaysender.protocol.hid.HidReportParser
import dev.carplaysender.protocol.iap2.Iap2ControlMessage
import dev.carplaysender.protocol.iap2.Iap2LinkPacket
import dev.carplaysender.protocol.iap2.Iap2Param
import dev.carplaysender.protocol.rtsp.RtspParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

class DecoderFuzzTest {

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** Produced by CPython's plistlib, an encoder independent of ours. */
    private val foreignPlist = hex("62706c6973743030de0102030405060708090a0b0c0d0e0f101112131415161718191a1b21526938536931365369333253693634536e6567537536345172517451665164517351755161546c6f6e6710c8110780120001117013000001000000000013ffffffffffffffd6140000000000000000800000000000000523404df851eb851eb809084f1014000102030405060708090a0b0c0d0e0f1011121357436172506c617968004300690074007400e00020d83dde97a31c1d1e10015178d11f20516e10025f11012c787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878787878000800250028002c003000340038003c003e00400042004400460048004a004f0051005400590062006b007c008500860087009e00a600b700bb00bd00bf00c200c400c600000000000002010000000000000022000000000000000000000000000001f6")

    private val expected = PlistValue.PDict(linkedMapOf(
        "i8" to PlistValue.PInt(200), "i16" to PlistValue.PInt(1920), "i32" to PlistValue.PInt(70000),
        "i64" to PlistValue.PInt(1L shl 40), "neg" to PlistValue.PInt(-42),
        "u64" to PlistValue.PInt(Long.MIN_VALUE + 5), // raw 64-bit pattern of 2^63 + 5
        "r" to PlistValue.PReal(59.94), "t" to PlistValue.PBool(true), "f" to PlistValue.PBool(false),
        "d" to PlistValue.PData(ByteArray(20) { it.toByte() }),
        "s" to PlistValue.PString("CarPlay"), "u" to PlistValue.PString("Città 🚗"),
        "a" to PlistValue.PArray(listOf(PlistValue.PInt(1), PlistValue.PString("x"), PlistValue.PDict(mapOf("n" to PlistValue.PInt(2))))),
        "long" to PlistValue.PString("x".repeat(300))
    ))

    @Test
    fun `decodes a plist written by an independent encoder`() {
        assertEquals(expected, BplistDecoder.decode(foreignPlist))
    }

    /** Whatever the bytes, decoders either succeed or throw IllegalArgumentException, nothing else. */
    @Test
    fun `mutated input never escapes with an unexpected exception`() {
        val csm = Iap2ControlMessage(0x5703, listOf(Iap2Param(1, "ssid".toByteArray()), Iap2Param(2, "pass".toByteArray()))).encode()
        val touch = hex("050D0922A102093875089501810215002501093375019501810295078103050126E80309307510950181020931810205090901C0050C0AB5000AB600810005010939250775048142")
        val targets = listOf<Pair<ByteArray, (ByteArray) -> Unit>>(
            foreignPlist to { BplistDecoder.decode(it) },
            csm to { Iap2ControlMessage.decodeAll(it) },
            Iap2LinkPacket.buildSyn().encode() to { Iap2LinkPacket.decode(it) },
            Tlv8.encode(listOf(6 to byteArrayOf(1), 3 to ByteArray(300))) to { Tlv8.decode(it) },
            "RTSP/1.0 200 OK\r\nCSeq: 7\r\nContent-Length: 4\r\n\r\nabcd".toByteArray() to { RtspParser.parseResponse(it) },
            touch to { HidReportParser.decodeReport(HidReportParser.parseDescriptor(it), ByteArray(16) { i -> i.toByte() }) }
        )
        val random = Random(20261231)
        for ((seed, decode) in targets) {
            decode(seed)
            repeat(20_000) {
                val input = seed.copyOf(if (random.nextInt(4) == 0) random.nextInt(seed.size + 1) else seed.size)
                repeat(random.nextInt(1, 5)) { if (input.isNotEmpty()) input[random.nextInt(input.size)] = random.nextInt().toByte() }
                try {
                    decode(input)
                } catch (_: IllegalArgumentException) {
                }
            }
        }
    }
}
