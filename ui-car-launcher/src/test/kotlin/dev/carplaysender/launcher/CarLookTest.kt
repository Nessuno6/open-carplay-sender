package dev.carplaysender.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class CarLookTest {
    @Test
    fun `automatic does what the car says, else what the phone does`() {
        assertEquals(true, CarLook.AUTO.isDark(carNight = true, phoneNight = false))
        assertEquals(false, CarLook.AUTO.isDark(carNight = false, phoneNight = true))
        assertEquals(true, CarLook.AUTO.isDark(carNight = null, phoneNight = true))
        assertEquals(false, CarLook.AUTO.isDark(carNight = null, phoneNight = false))
    }

    @Test
    fun `a chosen look stays`() {
        for (car in listOf(true, false, null)) for (phone in listOf(true, false)) {
            assertEquals(false, CarLook.LIGHT.isDark(car, phone))
            assertEquals(true, CarLook.DARK.isDark(car, phone))
        }
    }
}
