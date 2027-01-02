package dev.carplaysender.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.TickRow
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.launcher.NOTIFICATION_SOUNDS
import dev.carplaysender.launcher.NOTIFICATION_SOUNDS_HINT

/** Whether notifications make a sound while the car is connected. */
@Composable
internal fun NotificationSoundCard() {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    CardGroup {
        TickRow(NOTIFICATION_SOUNDS, settings.notificationSounds, summary = NOTIFICATION_SOUNDS_HINT, setting = true) {
            preferences.update { it.copy(notificationSounds = !it.notificationSounds) }
        }
    }
}
