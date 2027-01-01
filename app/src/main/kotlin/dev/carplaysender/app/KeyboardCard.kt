package dev.carplaysender.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.ListRow
import dev.carplaysender.dashboard.style.TickRow
import dev.carplaysender.launcher.CarKeyboard
import dev.carplaysender.launcher.CarPreferences

/** How text is typed into apps on the car screen. */
@Composable
internal fun KeyboardCard() {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    CardGroup {
        ListRow("Keyboard in the car", summary = "Opens when you choose a text field on the car screen")
        for (keyboard in CarKeyboard.entries) {
            TickRow(keyboard.label, keyboard == settings.keyboard, summary = keyboard.about, single = true) { preferences.update { it.copy(keyboard = keyboard) } }
        }
    }
}
