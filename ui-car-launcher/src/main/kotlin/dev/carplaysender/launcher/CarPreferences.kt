package dev.carplaysender.launcher

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CarSettings(
    val mapApp: String? = null,
    val musicApp: String? = null,
    val hiddenApps: Set<String> = emptySet(),
    /** 160 to 240: how large content is, see ShizukuDisplaySource.densityFor. */
    val baseDpi: Int = 200,
    /** Show the taskbar below the apps. Applied when the display starts. */
    val taskbar: Boolean = true
)

/** The launcher's settings; one instance per process so every window sees changes at once. */
class CarPreferences private constructor(private val prefs: SharedPreferences) {
    private val _settings = MutableStateFlow(
        CarSettings(
            mapApp = prefs.getString("map", null),
            musicApp = prefs.getString("music", null),
            hiddenApps = prefs.getStringSet("hidden", null).orEmpty().toSet(),
            baseDpi = prefs.getInt("dpi", 200),
            taskbar = prefs.getBoolean("taskbar", true)
        )
    )
    val settings: StateFlow<CarSettings> = _settings.asStateFlow()

    fun update(change: (CarSettings) -> CarSettings) {
        val next = change(_settings.value)
        _settings.value = next
        prefs.edit().putString("map", next.mapApp).putString("music", next.musicApp)
            .putStringSet("hidden", next.hiddenApps).putInt("dpi", next.baseDpi).putBoolean("taskbar", next.taskbar).apply()
    }

    companion object {
        @Volatile private var instance: CarPreferences? = null

        fun get(context: Context): CarPreferences = instance ?: synchronized(this) {
            instance ?: CarPreferences(context.applicationContext.getSharedPreferences("car_launcher", Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
