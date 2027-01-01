package dev.carplaysender.launcher

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.location.Location
import android.location.LocationManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.roundToInt

/** What [CarSettings.weather] needs. */
const val WEATHER_PERMISSION = Manifest.permission.ACCESS_COARSE_LOCATION

enum class Sky(val label: String) { CLEAR("Clear"), PARTLY("Partly cloudy"), CLOUDY("Cloudy"), FOG("Fog"), RAIN("Rain"), SNOW("Snow"), STORM("Storm") }

data class Weather(val sky: Sky, val day: Boolean, val celsius: Double) {
    fun temperature(fahrenheit: Boolean) = "${(if (fahrenheit) celsius * 9 / 5 + 32 else celsius).roundToInt()}°"

    companion object {
        /** @param code of the World Meteorological Organization */
        fun sky(code: Int): Sky = when (code) {
            0, 1 -> Sky.CLEAR
            2 -> Sky.PARTLY
            45, 48 -> Sky.FOG
            in 51..67, in 80..82 -> Sky.RAIN
            in 71..77, 85, 86 -> Sky.SNOW
            in 95..99 -> Sky.STORM
            else -> Sky.CLOUDY
        }

        /** Reads an answer of Open-Meteo; null if it is not one. */
        fun parse(json: String): Weather? = try {
            val now = JSONObject(json).getJSONObject("current")
            Weather(sky(now.getInt("weather_code")), now.getInt("is_day") == 1, now.getDouble("temperature_2m"))
        } catch (_: JSONException) {
            null
        }
    }
}

/** The weather where the phone is, from open-meteo.com, which needs neither an account nor a key. */
internal object WeatherSource {
    private const val TAG = "Weather"
    const val FRESH_MS = 30 * 60_000L
    private const val OLD_MS = 2 * 3_600_000L
    private val mutex = Mutex()
    private var last: Weather? = null
    private var lastMs = 0L

    /** Null without permission or a position. Without internet, such as in a tunnel, the last one stays for a while. */
    suspend fun now(context: Context): Weather? = mutex.withLock {
        val age = System.currentTimeMillis() - lastMs
        if (last != null && age < FRESH_MS) return@withLock last
        val fresh = withContext(Dispatchers.IO) { position(context)?.let(::load) }
        if (fresh != null) {
            last = fresh
            lastMs = System.currentTimeMillis()
        } else if (age > OLD_MS) {
            last = null
        }
        last
    }

    @SuppressLint("MissingPermission") // checked first
    private fun position(context: Context): Location? {
        if (context.checkSelfPermission(WEATHER_PERMISSION) != PackageManager.PERMISSION_GRANTED) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        return manager.allProviders.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    /** About ten kilometres are close enough for the weather, and nobody needs to know more. */
    fun address(latitude: Double, longitude: Double) =
        "https://api.open-meteo.com/v1/forecast?latitude=%.1f&longitude=%.1f&current=temperature_2m,weather_code,is_day".format(Locale.ROOT, latitude, longitude)

    private fun load(at: Location): Weather? {
        val connection = URL(address(at.latitude, at.longitude)).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            if (connection.responseCode != 200) null else Weather.parse(connection.inputStream.bufferedReader().use { it.readText() })
        } catch (e: IOException) {
            Log.i(TAG, "No weather: ${e.javaClass.simpleName}")
            null
        } finally {
            connection.disconnect()
        }
    }
}

internal fun usesFahrenheit(): Boolean =
    LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US
