package dev.carplaysender.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherTest {
    @Test
    fun `an answer of the weather service is read`() {
        val rain = Weather.parse("""{"latitude":44.0,"current":{"time":"2027-01-01T22:00","interval":900,"temperature_2m":4.6,"weather_code":61,"is_day":0}}""")
        assertEquals(Weather(Sky.RAIN, day = false, celsius = 4.6), rain)
        assertEquals("5°", rain!!.temperature(fahrenheit = false))
        assertEquals("40°", rain.temperature(fahrenheit = true))
        assertNull(Weather.parse("""{"error":true}"""))
        assertNull(Weather.parse("<html>"))
    }

    @Test
    fun `every kind of weather has its sky`() {
        val skies = mapOf(0 to Sky.CLEAR, 2 to Sky.PARTLY, 3 to Sky.CLOUDY, 45 to Sky.FOG, 55 to Sky.RAIN, 82 to Sky.RAIN, 75 to Sky.SNOW, 86 to Sky.SNOW, 95 to Sky.STORM, 1234 to Sky.CLOUDY)
        for ((code, sky) in skies) assertEquals("code $code", sky, Weather.sky(code))
    }

    @Test
    fun `the position is rounded, and written the same way in every language`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ITALY)
            assertTrue(WeatherSource.address(12.34567, -98.76543).contains("latitude=12.3&longitude=-98.8&"))
        } finally {
            Locale.setDefault(before)
        }
    }
}
