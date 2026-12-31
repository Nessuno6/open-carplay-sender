package dev.carplaysender.protocol

import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.hid.HidReportParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Descriptor constructs allowed by USB HID 1.11 that head units use beyond the basic cases. */
class HidDescriptorSemanticsTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun decode(descriptor: ByteArray, vararg report: Int) =
        HidReportParser.decodeReport(HidReportParser.parseDescriptor(descriptor), bytes(*report))

    /** One finger: tip(1) + pad(7) + X(8) + Y(8), logical max written as the single byte 0xFF. */
    @Test
    fun `logical maximum 0xFF with non-negative minimum means 255`() {
        val d = bytes(
            0x05, 0x0D, 0x09, 0x42, 0x15, 0, 0x25, 1, 0x75, 1, 0x95, 1, 0x81, 2,
            0x75, 7, 0x81, 3,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x25, 0xFF, 0x75, 8, 0x95, 2, 0x81, 2
        )
        val p = (decode(d, 1, 0xFF, 0x33).single() as HidInputEvent.MultiTouch).points.single()
        assertEquals(1f, p.xNorm, 0.001f)
        assertEquals(0.2f, p.yNorm, 0.001f)
    }

    private fun finger(contactIdFirst: Boolean): ByteArray {
        val id = bytes(0x05, 0x0D, 0x09, 0x51, 0x25, 0x0F, 0x75, 8, 0x95, 1, 0x81, 2)
        val tip = bytes(0x05, 0x0D, 0x09, 0x42, 0x25, 1, 0x75, 8, 0x95, 1, 0x81, 2)
        val xy = bytes(0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x25, 100, 0x75, 8, 0x95, 2, 0x81, 2)
        val body = if (contactIdFirst) id + tip + xy else tip + xy + id
        return bytes(0x05, 0x0D, 0x09, 0x22, 0xA1, 0x02, 0x15, 0) + body + bytes(0xC0)
    }

    @Test
    fun `contact id binds to its own finger wherever it sits in the collection`() {
        val first = decode(finger(true) + finger(true), 4, 1, 10, 20, 7, 1, 30, 40)
        val last = decode(finger(false) + finger(false), 1, 10, 20, 4, 1, 30, 40, 7)
        for (events in listOf(first, last)) {
            val pts = (events.single() as HidInputEvent.MultiTouch).points
            assertEquals(listOf(4, 7), pts.map { it.pointerId })
            assertEquals(listOf(0.1f, 0.3f), pts.map { it.xNorm })
        }
    }

    @Test
    fun `four-byte usage carries its own usage page`() {
        val d = bytes(0x05, 0x01, 0x0B, 0x24, 0x02, 0x0C, 0x00, 0x15, 0, 0x25, 1, 0x75, 8, 0x95, 1, 0x81, 2)
        assertEquals(listOf(HidInputEvent.Button(CarButton.BACK, true)), decode(d, 1))
    }

    @Test
    fun `push and pop restore global state`() {
        val d = bytes(
            0x05, 0x0C, 0x15, 0, 0x25, 1, 0x75, 8, 0x95, 1,
            0xA4, 0x05, 0x01, 0x75, 16, 0xB4,
            0x0A, 0x23, 0x02, 0x81, 2
        )
        assertEquals(listOf(HidInputEvent.Button(CarButton.HOME, true)), decode(d, 1))
    }

    @Test
    fun `telephony hook and drop map to phone buttons`() {
        val d = bytes(0x05, 0x0B, 0x15, 0, 0x25, 1, 0x75, 1, 0x95, 2, 0x09, 0x20, 0x09, 0x26, 0x81, 2, 0x75, 6, 0x95, 1, 0x81, 3)
        assertEquals(
            listOf(HidInputEvent.Button(CarButton.PHONE_CALL, true), HidInputEvent.Button(CarButton.PHONE_DROP, false)),
            decode(d, 1)
        )
    }

    /** Array input: the report carries the index of the pressed usage, 0 meaning none. */
    @Test
    fun `consumer array input reports the selected usage`() {
        val d = bytes(
            0x05, 0x0C, 0x15, 1, 0x25, 3, 0x09, 0xB5, 0x09, 0xB6, 0x09, 0xCD, 0x75, 8, 0x95, 1, 0x81, 0
        )
        assertEquals(true, HidInputEvent.Button(CarButton.PREV_TRACK, true) in decode(d, 2))
        assertEquals(false, decode(d, 0).any { it is HidInputEvent.Button && it.pressed })
    }

    // The next four descriptors are the ones LIVI and AllPlay advertise in /info.

    @Test
    fun `CarPlay receiver touchscreen with Touch and Transducer Index usages`() {
        val finger = bytes(
            0x05, 0x0D, 0x09, 0x22, 0xA1, 0x02, 0x09, 0x38, 0x75, 8, 0x95, 1, 0x81, 2,
            0x15, 0, 0x25, 1, 0x09, 0x33, 0x75, 1, 0x95, 1, 0x81, 2, 0x95, 7, 0x81, 3,
            0x05, 0x01, 0x26, 0xE8, 0x03, 0x09, 0x30, 0x75, 16, 0x95, 1, 0x81, 2,
            0x26, 0xF4, 0x01, 0x09, 0x31, 0x81, 2, 0xC0
        )
        val events = decode(finger + finger, 0, 1, 0xF4, 0x01, 0x7D, 0x00, 1, 0, 0, 0, 0, 0)
        assertEquals(
            listOf(HidInputEvent.MultiTouch(listOf(
                HidInputEvent.TouchPoint(0, true, 0.5f, 0.25f),
                HidInputEvent.TouchPoint(1, false, 0f, 0f)
            ))),
            events
        )
    }

    @Test
    fun `CarPlay receiver knob reports select, nudge and rotation`() {
        val d = bytes(
            0x05, 0x01, 0x09, 0x08, 0xA1, 0x01, 0x05, 0x09, 0x09, 0x01, 0x15, 0, 0x25, 1, 0x75, 1, 0x95, 1, 0x81, 2,
            0x05, 0x0C, 0x0A, 0x23, 0x02, 0x0A, 0x24, 0x02, 0x95, 2, 0x81, 2, 0x95, 5, 0x81, 1,
            0x05, 0x01, 0x09, 0x01, 0xA1, 0x00, 0x09, 0x30, 0x09, 0x31, 0x15, 0x81, 0x25, 0x7F, 0x75, 8, 0x95, 2, 0x81, 2, 0xC0,
            0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 8, 0x95, 1, 0x81, 6, 0xC0
        )
        assertEquals(true, HidInputEvent.Button(CarButton.SELECT, true) in decode(d, 1, 0, 0, 0))
        fun dpad(x: Int, y: Int) = decode(d, 0, x, y, 0).filterIsInstance<HidInputEvent.Dpad>().single()
        assertEquals(HidInputEvent.Dpad(up = false, down = false, left = false, right = true), dpad(0x7F, 0))
        assertEquals(HidInputEvent.Dpad(up = true, down = false, left = false, right = false), dpad(0, 0x81))
        assertEquals(HidInputEvent.Dpad(up = false, down = false, left = false, right = false), dpad(0, 0))
        assertEquals(true, HidInputEvent.RotaryKnob(-1) in decode(d, 0, 0, 0, 0xFF))
    }

    private fun pressed(events: List<HidInputEvent>) =
        events.filterIsInstance<HidInputEvent.Button>().filter { it.pressed }.map { it.key }

    @Test
    fun `CarPlay receiver media key array`() {
        val d = bytes(
            0x05, 0x0C, 0x09, 0x01, 0xA1, 0x01, 0x15, 0, 0x25, 6, 0x05, 0x0C, 0x0A, 0, 0, 0x0A, 0xB0, 0, 0x0A, 0xB1, 0,
            0x0A, 0xCD, 0, 0x0A, 0xB5, 0, 0x0A, 0xB6, 0, 0x0A, 0x9E, 0x02, 0x75, 8, 0x95, 1, 0x81, 0, 0xC0
        )
        assertEquals(
            listOf(emptyList(), listOf(CarButton.PLAY), listOf(CarButton.PAUSE), listOf(CarButton.PLAY_PAUSE),
                listOf(CarButton.NEXT_TRACK), listOf(CarButton.PREV_TRACK)),
            (0..5).map { pressed(decode(d, it)) }
        )
    }

    @Test
    fun `telephony array keeps its page when another page follows for the last usage`() {
        val d = bytes(
            0x05, 0x0B, 0x15, 0, 0x25, 4, 0x09, 0x00, 0x09, 0x20, 0x09, 0x21, 0x09, 0x26, 0x05, 0x07, 0x09, 0x2A,
            0x75, 8, 0x95, 1, 0x81, 0
        )
        assertEquals(listOf(CarButton.PHONE_CALL), pressed(decode(d, 1)))
        assertEquals(listOf(CarButton.PHONE_DROP), pressed(decode(d, 3)))
        assertEquals(emptyList<CarButton>(), pressed(decode(d, 0)))
    }

    @Test
    fun `usages and usage ranges accumulate in order`() {
        val d = bytes(0x05, 0x0C, 0x09, 0xCD, 0x19, 0xB5, 0x29, 0xB6, 0x15, 0, 0x25, 1, 0x75, 1, 0x95, 3, 0x81, 2)
        assertEquals(listOf(CarButton.PLAY_PAUSE), pressed(decode(d, 1)))
        assertEquals(listOf(CarButton.PREV_TRACK), pressed(decode(d, 4)))
    }

    @Test
    fun `four-way and eight-way hats map to directions with a neutral null state`() {
        fun hat(max: Int, value: Int) = decode(
            bytes(0x05, 0x01, 0x09, 0x39, 0x15, 0, 0x25, max, 0x75, 4, 0x95, 1, 0x81, 0x42), value
        ).single() as HidInputEvent.Dpad
        val up = HidInputEvent.Dpad(up = true, down = false, left = false, right = false)
        val right = HidInputEvent.Dpad(up = false, down = false, left = false, right = true)
        val neutral = HidInputEvent.Dpad(up = false, down = false, left = false, right = false)
        assertEquals(listOf(up, right, neutral), listOf(hat(3, 0), hat(3, 1), hat(3, 4)))
        assertEquals(listOf(up, right, neutral), listOf(hat(7, 0), hat(7, 2), hat(7, 8)))
        assertEquals(HidInputEvent.Dpad(up = true, down = false, left = true, right = false), hat(7, 7))
    }
}
