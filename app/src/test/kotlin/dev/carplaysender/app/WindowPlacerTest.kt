package dev.carplaysender.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowPlacerTest {
    private val placer = WindowPlacer()

    @Test
    fun correctsANewWindowOnce() {
        assertTrue(placer.needsPlace(1, outside = false))
        assertFalse(placer.needsPlace(1, outside = false))
        assertTrue(placer.needsPlace(2, outside = false))
    }

    @Test
    fun triesAgainWhileAWindowCoversTheBarsButGivesUp() {
        assertEquals(4, (1..10).count { placer.needsPlace(1, outside = true) })
        placer.keepOnly(emptySet())
        assertTrue(placer.needsPlace(1, outside = true))
    }
}
