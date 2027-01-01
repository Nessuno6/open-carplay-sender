package dev.carplaysender.app

import dev.carplaysender.launcher.Combo
import org.junit.Assert.assertEquals
import org.junit.Test

class CombosCardTest {
    @Test
    fun `shares add up to the whole screen`() {
        assertEquals("70% · 30%", shares(Combo(listOf("a", "b"), 70)))
        assertEquals("70% · 15% · 15%", shares(Combo(listOf("a", "b", "c"), 70)))
        assertEquals("75% · 12.5% · 12.5%", shares(Combo(listOf("a", "b", "c"), 75)))
    }
}
