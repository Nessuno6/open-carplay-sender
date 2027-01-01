package dev.carplaysender.app

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.TickRow
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.launcher.WEATHER_PERMISSION

/** Weather behind the greeting. Off until the user wants it, because it tells a weather service roughly where the phone is. */
@Composable
internal fun WeatherSetting() {
    val context = LocalContext.current
    val preferences = CarPreferences.get(context)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(context.checkSelfPermission(WEATHER_PERMISSION) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        preferences.update { settings -> settings.copy(weather = it) }
    }
    val on = settings.weather && allowed
    CardGroup {
        TickRow(
            "Weather on the home page", on, setting = true,
            summary = "A picture of the sky behind the greeting. Sends your position, rounded to about 10 km, to open-meteo.com, which provides the weather"
        ) { if (on || allowed) preferences.update { it.copy(weather = !on) } else ask.launch(WEATHER_PERMISSION) }
    }
}
