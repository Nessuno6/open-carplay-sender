package dev.carplaysender.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The first two tests are based on those in djulemidas' fork (MIT). */
class EncoderSizeTest {
    @Test
    fun usesTheFullSizeIfItCan() {
        assertEquals(720 to 1280, encoderSize(720, 1280, 16, 16) { _, _ -> true })
        assertEquals(1920 to 1080, encoderSize(1920, 1080, 2, 2) { _, _ -> true })
        assertEquals(1920 to 720, encoderSize(1920, 720, 2, 2) { _, _ -> true })
    }

    @Test
    fun keepsTheShapeUnderTheEncodersLimits() {
        assertEquals(720 to 1280, encoderSize(1080, 1920, 16, 16) { _, h -> h <= 1280 })
        for ((width, height) in listOf(1023 to 1801, 1280 to 542, 2560 to 1100, 800 to 480, 1888 to 708)) {
            val (w, h) = encoderSize(width, height, 16, 16) { _, _ -> true }!!
            assertTrue("$w x $h for $width x $height", w <= width && h <= height && w % 16 == 0 && h % 16 == 0)
            assertTrue("$w x $h for $width x $height is stretched", abs(w.toDouble() * height / (h * width) - 1) <= .0102)
        }
    }

    @Test
    fun takesTheClosestShapeRatherThanNothing() {
        assertEquals(1024 to 512, encoderSize(1024, 524, 1024, 512) { _, _ -> true })
        assertNull(encoderSize(1280, 720, 16, 16) { _, _ -> false })
    }
}
