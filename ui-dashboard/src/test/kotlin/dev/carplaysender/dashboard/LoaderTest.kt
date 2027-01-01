package dev.carplaysender.dashboard

import dev.carplaysender.dashboard.oneui.loaderDistance
import dev.carplaysender.dashboard.oneui.loaderScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LoaderTest {
    @Test
    fun `the dots fall together, swell and jump back without a break`() {
        assertEquals(84f, loaderDistance(0f), .01f)
        assertEquals(84f, loaderDistance(2_000f), .01f)
        assertEquals(1f, loaderScale(0f), .01f)
        assertEquals(1f, loaderScale(2_000f), .01f)
        assertEquals("largest when together", 2f, loaderScale(1_099f), .01f)
        assertEquals(5f, loaderDistance(1_099f), .1f)
        for (ms in 1..2_000) {
            assertTrue("no jump at $ms ms", abs(loaderDistance(ms.toFloat()) - loaderDistance(ms - 1f)) < 1.5f)
            assertTrue("no jump in size at $ms ms", abs(loaderScale(ms.toFloat()) - loaderScale(ms - 1f)) < .05f)
        }
    }
}
