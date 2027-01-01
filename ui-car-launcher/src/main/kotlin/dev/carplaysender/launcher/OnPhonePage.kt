package dev.carplaysender.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

/** In the place of apps that the user opened on the phone, instead of letting them vanish without a word. */
@Composable
internal fun OnPhonePage(host: CarLauncherHost, state: CarUiState, catalog: AppCatalog?) {
    if (state.onPhone.isEmpty()) return // about to close
    val apps = state.onPhone.mapNotNull { catalog?.find(it) }
    Column(
        Modifier.fillMaxSize().padding(CarDimens.Margin),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
    ) {
        if (Style.expressive) ExpressiveAppShape(apps.takeLast(3)) else Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (app in apps.takeLast(3)) Image(app.icon, null, Modifier.size(64.dp))
        }
        Text(onPhoneTitle(apps.map { it.label }), style = if (Style.expressive) Style.type.hero else Style.type.toolbarTitle, color = Style.colors.onSurface, textAlign = TextAlign.Center)
        Text(
            if (state.onPhone.size == 1) "Press Home to bring it back" else "Press Home to bring them back",
            style = Style.type.body, color = Style.colors.onSurfaceVariant, textAlign = TextAlign.Center
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Bring back", accent = true, host::home)
            Action("All apps", accent = false) { host.show(CarPage.APPS) }
        }
    }
}

internal fun onPhoneTitle(labels: List<String>): String = when (labels.size) {
    0 -> "Open on your phone"
    1 -> "${labels[0]} is open on your phone"
    2 -> "${labels[0]} and ${labels[1]} are open on your phone"
    else -> "${labels.size} apps are open on your phone"
}

@Composable
private fun Action(label: String, accent: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 52.dp).clip(Style.shapes.capsule).background(if (accent) Style.colors.accent else CarColors.Shortcuts)
            .pressable(RecoilKind.Button, Style.shapes.capsule, onClick = onClick).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, style = Style.type.button, color = if (accent) Style.onAccent else Style.colors.onSurface, maxLines = 1) }
}
