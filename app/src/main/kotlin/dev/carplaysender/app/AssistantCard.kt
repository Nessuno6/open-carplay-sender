package dev.carplaysender.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.ListRow
import dev.carplaysender.dashboard.style.TickRow
import dev.carplaysender.launcher.Assistant
import dev.carplaysender.launcher.Assistants
import dev.carplaysender.launcher.CarPreferences

/** Who answers on the car screen and to the car's voice button. The phone's own assistant stays as it is. */
@Composable
internal fun AssistantCard(installed: List<Assistant>) {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    val chosen = Assistants.choose(installed, settings.assistant)
    CardGroup {
        ListRow("Assistant in the car", summary = "For the car screen and the voice button of your car")
        for (assistant in installed) {
            TickRow(assistant.label, assistant == chosen, single = true) { preferences.update { it.copy(assistant = assistant.packageName) } }
        }
    }
}
