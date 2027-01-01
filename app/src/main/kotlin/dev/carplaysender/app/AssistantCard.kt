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
import dev.carplaysender.launcher.MICROPHONE_CHOICES
import dev.carplaysender.launcher.MICROPHONE_HINT

/** Whose microphone the assistant hears you through in the car. */
@Composable
internal fun AssistantMicrophoneCard() {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    CardGroup {
        ListRow("Assistant's microphone", summary = MICROPHONE_HINT)
        for ((car, label) in MICROPHONE_CHOICES) {
            TickRow(label, car == settings.assistantHearsCar, single = true) { preferences.update { it.copy(assistantHearsCar = car) } }
        }
    }
}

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
