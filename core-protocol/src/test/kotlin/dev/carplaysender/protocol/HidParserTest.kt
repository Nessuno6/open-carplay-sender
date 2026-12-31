package dev.carplaysender.protocol

import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.hid.HidReportParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HidParserTest {

    @Test
    fun `decodes single-touch digitizer report with normalized coordinates`() {
        // Minimal CarPlay touchscreen HID descriptor: TipSwitch (1b) + 7b pad + X (16b, 0..1000) + Y (16b, 0..500)
        val descriptor = byteArrayOf(
            0x05, 0x0D,                   // Usage Page (Digitizer)
            0x09, 0x42,                   // Usage (Tip Switch)
            0x15, 0x00, 0x25, 0x01,       // Logical Min 0, Max 1
            0x75, 0x01, 0x95.toByte(), 0x01, // Report Size 1, Count 1
            0x81.toByte(), 0x02,          // Input (Data, Var, Abs)
            0x75, 0x07, 0x95.toByte(), 0x01, // 7-bit padding
            0x81.toByte(), 0x03,          // Input (Const)
            0x05, 0x01,                   // Usage Page (Generic Desktop)
            0x09, 0x30,                   // Usage (X)
            0x15, 0x00, 0x26, 0xE8.toByte(), 0x03, // Logical Min 0, Max 1000
            0x75, 0x10, 0x95.toByte(), 0x01, // 16-bit X
            0x81.toByte(), 0x02,
            0x09, 0x31,                   // Usage (Y)
            0x15, 0x00, 0x26, 0xF4.toByte(), 0x01, // Logical Min 0, Max 500
            0x75, 0x10, 0x95.toByte(), 0x01, // 16-bit Y
            0x81.toByte(), 0x02
        )

        val parsed = HidReportParser.parseDescriptor(descriptor)
        // Tip=1, X=500 (0x01F4 LE), Y=250 (0x00FA LE)
        val report = byteArrayOf(0x01, 0xF4.toByte(), 0x01, 0xFA.toByte(), 0x00)
        val events = HidReportParser.decodeReport(parsed, report)

        assertEquals(1, events.size)
        val touch = events[0] as HidInputEvent.MultiTouch
        assertEquals(1, touch.points.size)
        assertTrue(touch.points[0].isDown)
        assertEquals(0.5f, touch.points[0].xNorm, 0.001f)
        assertEquals(0.5f, touch.points[0].yNorm, 0.001f)
    }

    @Test
    fun `sign-extends negative rotary wheel delta`() {
        val descriptor = byteArrayOf(
            0x05, 0x01,                   // Generic Desktop
            0x09, 0x38,                   // Wheel
            0x15, 0x81.toByte(),          // Logical Min (-127)
            0x25, 0x7F,                   // Logical Max (127)
            0x75, 0x08, 0x95.toByte(), 0x01,
            0x81.toByte(), 0x06           // Input (Data, Var, Rel)
        )

        val parsed = HidReportParser.parseDescriptor(descriptor)
        val events = HidReportParser.decodeReport(parsed, byteArrayOf((-3).toByte()))
        assertEquals(listOf(HidInputEvent.RotaryKnob(-3)), events)
    }
}
