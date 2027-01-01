package dev.carplaysender.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiChip
import dev.carplaysender.dashboard.oneui.OneUiListRow
import dev.carplaysender.dashboard.oneui.OneUiShapes

@Composable
internal fun CarSettingsPage(host: CarLauncherHost, catalog: AppCatalog?) {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        PageHeader("Car settings") { host.show(CarPage.APPS) }
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "map") {
                Choices("Map app", catalog?.mapApps.orEmpty(), catalog?.mapApp(settings)) { app -> preferences.update { it.copy(mapApp = app.packageName) } }
            }
            item(key = "music") {
                Choices("Music app", catalog?.musicApps.orEmpty(), catalog?.musicApp(settings)) { app -> preferences.update { it.copy(musicApp = app.packageName) } }
            }
            item(key = "taskbar") {
                Column(Modifier.clip(OneUiShapes.Card).background(CarColors.Card)) {
                    OneUiListRow(
                        "Taskbar",
                        summary = (if (settings.taskbar) "Shown" else "Hidden, for more room") + " · Changes the next time the car connects",
                        showDivider = false
                    ) { preferences.update { it.copy(taskbar = !it.taskbar) } }
                }
            }
            item(key = "assistant") {
                Column(Modifier.clip(OneUiShapes.Card).background(CarColors.Card)) {
                    OneUiListRow(
                        "Assistant",
                        summary = if (settings.assistantOverApps) "Floats over your apps. It does not see your phone's screen when opened here" else "Opens in a card and sees your phone's screen",
                        showDivider = false
                    ) { preferences.update { it.copy(assistantOverApps = !it.assistantOverApps) } }
                }
            }
            item(key = "combos") {
                Column(Modifier.clip(OneUiShapes.Card).background(CarColors.Card)) {
                    OneUiListRow("App combinations", summary = "Choose which apps open together in the phone app, under Settings", showDivider = false)
                }
            }
            item(key = "apps-title") {
                Text("Apps shown on the car screen", style = OneUi.type.sectionLabel, color = OneUi.colors.onSurfaceVariant, modifier = Modifier.padding(start = 14.dp, top = 6.dp))
            }
            items(catalog?.apps.orEmpty(), key = { it.packageName }) { app ->
                val hidden = app.packageName in settings.hiddenApps
                Column(Modifier.clip(OneUiShapes.Card).background(CarColors.Card)) {
                    OneUiListRow(app.label, value = if (hidden) null else "Shown", summary = if (hidden) "Hidden" else null, showDivider = false) {
                        preferences.update { it.copy(hiddenApps = if (hidden) it.hiddenApps - app.packageName else it.hiddenApps + app.packageName) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(title: String, apps: List<CarApp>, selected: CarApp?, onSelect: (CarApp) -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(OneUiShapes.Card).background(CarColors.Card).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, style = OneUi.type.listPrimary, color = OneUi.colors.onSurface)
        if (apps.isEmpty()) Text("None installed", style = OneUi.type.listSecondary, color = OneUi.colors.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            apps.forEach { app -> OneUiChip(app.label, selected = app == selected) { onSelect(app) } }
        }
    }
}
