package dev.carplaysender.protocol

import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BplistCodecTest {

    @Test
    fun `round-trip CarPlay info-like dictionary with nested types and negative ints`() {
        val original = PlistValue.PDict(
            linkedMapOf(
                "name" to PlistValue.PString("CarPlay HeadUnit 🚗"),
                "widthPixels" to PlistValue.PInt(1920),
                "heightPixels" to PlistValue.PInt(720),
                "negativeOffset" to PlistValue.PInt(-42),
                "fps" to PlistValue.PReal(60.0),
                "supportsMultiTouch" to PlistValue.PBool(true),
                "hidDescriptor" to PlistValue.PData(ByteArray(32) { it.toByte() }),
                "streams" to PlistValue.PArray(
                    listOf(
                        PlistValue.PDict(mapOf("type" to PlistValue.PInt(110), "id" to PlistValue.PString("main"))),
                        PlistValue.PDict(mapOf("type" to PlistValue.PInt(100), "id" to PlistValue.PString("audio")))
                    )
                )
            )
        )

        val encoded = BplistEncoder.encode(original)
        val decoded = BplistDecoder.decode(encoded)
        assertEquals(original, decoded)
    }
}
