package dev.carplaysender.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.Choices
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.launcher.STYLE_CHOICES

/** One UI or Material 3 Expressive, for the phone app and the car screen alike. */
@Composable
internal fun AppearanceCard() {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    CardGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Style", style = Style.type.listPrimary, color = Style.colors.onSurface)
            Text("For this app and the car screen", style = Style.type.listSecondary, color = Style.colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
            Choices(STYLE_CHOICES, settings.style) { style -> preferences.update { it.copy(style = style) } }
        }
    }
}
