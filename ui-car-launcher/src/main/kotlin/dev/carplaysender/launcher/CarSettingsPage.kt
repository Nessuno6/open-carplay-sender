package dev.carplaysender.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.Choices
import dev.carplaysender.dashboard.style.ListRow
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.TickRow

@Composable
internal fun CarSettingsPage(host: CarLauncherHost, catalog: AppCatalog?) {
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val assistants = remember { Assistants.installed(context) }
    Column(Modifier.fillMaxSize()) {
        PageHeader("Car settings") { host.show(CarPage.APPS) }
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "style") {
                Options("Style", STYLE_CHOICES, settings.style, hint = "For the car screen and the phone app") { style -> preferences.update { it.copy(style = style) } }
            }
            item(key = "look") {
                Options(
                    "Look", listOf(CarLook.AUTO to "Automatic", CarLook.LIGHT to "Light", CarLook.DARK to "Dark"), settings.look,
                    hint = "Automatic follows the car's day and night mode, or your phone if the car has none"
                ) { look -> preferences.update { it.copy(look = look) } }
            }
            item(key = "map") {
                AppChoice("Map app", catalog?.mapApps.orEmpty(), catalog?.mapApp(settings)) { app -> preferences.update { it.copy(mapApp = app.packageName) } }
            }
            item(key = "music") {
                AppChoice("Music app", catalog?.musicApps.orEmpty(), catalog?.musicApp(settings)) { app -> preferences.update { it.copy(musicApp = app.packageName) } }
            }
            item(key = "taskbar") {
                Tick("Show the taskbar", settings.taskbar, "The bar at the bottom. Changes the next time the car connects", setting = true) {
                    preferences.update { it.copy(taskbar = !it.taskbar) }
                }
            }
            item(key = "greeting-card") {
                Tick("Show the greeting card", settings.greetingCard, "Show the greeting, date and weather on Home. When hidden, music fills the space", setting = true) {
                    preferences.update { it.copy(greetingCard = !it.greetingCard) }
                }
            }
            if (assistants.size > 1) item(key = "assistant") {
                Options("Assistant", assistants.map { it to it.label }, Assistants.choose(assistants, settings.assistant), hint = "Also answers to the voice button of your car") { assistant ->
                    preferences.update { it.copy(assistant = assistant.packageName) }
                }
            }
            item(key = "assistant-floats") {
                Tick("Assistant floats over your apps", settings.assistantOverApps, "It does not see your phone's screen then. Without this it opens in a card", setting = true) {
                    preferences.update { it.copy(assistantOverApps = !it.assistantOverApps) }
                }
            }
            if (assistants.isNotEmpty()) item(key = "assistant-microphone") {
                Options("Assistant's microphone", MICROPHONE_CHOICES, settings.assistantHearsCar, hint = MICROPHONE_HINT) { car ->
                    preferences.update { it.copy(assistantHearsCar = car) }
                }
            }
            item(key = "notification-sounds") {
                Tick(NOTIFICATION_SOUNDS, settings.notificationSounds, NOTIFICATION_SOUNDS_HINT, setting = true) {
                    preferences.update { it.copy(notificationSounds = !it.notificationSounds) }
                }
            }
            item(key = "phone-calls") {
                Tick(PHONE_CALLS, settings.phoneCalls, PHONE_CALLS_HINT, setting = true) {
                    preferences.update { it.copy(phoneCalls = !it.phoneCalls) }
                }
            }
            item(key = "keyboard") {
                Options("Keyboard", CarKeyboard.entries.map { it to it.label }, settings.keyboard, hint = settings.keyboard.about) { keyboard ->
                    preferences.update { it.copy(keyboard = keyboard) }
                }
            }
            item(key = "combos") {
                Column(Modifier.clip(Style.shapes.card).background(CarColors.Card)) {
                    ListRow("App combinations", summary = "Choose which apps open together in the phone app, under Settings", showDivider = false)
                }
            }
            item(key = "apps-title") {
                Text("Apps shown on the car screen", style = Style.type.sectionLabel, color = Style.colors.onSurfaceVariant, modifier = Modifier.padding(start = 14.dp, top = 6.dp))
            }
            items(catalog?.apps.orEmpty(), key = { it.packageName }) { app ->
                val hidden = app.packageName in settings.hiddenApps
                Tick(app.label, !hidden) {
                    preferences.update { it.copy(hiddenApps = if (hidden) it.hiddenApps - app.packageName else it.hiddenApps + app.packageName) }
                }
            }
        }
    }
}

@Composable
private fun AppChoice(title: String, apps: List<CarApp>, selected: CarApp?, onSelect: (CarApp) -> Unit) =
    Options(title, apps.map { it to it.label }, selected, hint = if (apps.isEmpty()) "None installed" else null, onSelect)

/** A list of which one can be ticked. A long one stays folded, showing what is chosen, until it is tapped. */
@Composable
private fun <T> Options(title: String, options: List<Pair<T & Any, String>>, selected: T?, hint: String?, onSelect: (T & Any) -> Unit) {
    val long = options.size > 4
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(Style.shapes.card).background(CarColors.Card)) {
        ListRow(
            title, summary = hint, value = if (long) options.firstOrNull { it.first == selected }?.second else null, showDivider = false,
            onClick = if (long) ({ open = !open }) else null
        )
        if (Style.expressive && options.size in 2..4) {
            return@Column Choices(options, selected, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), onSelect)
        }
        if (!long || open) options.forEach { (option, label) ->
            TickRow(label, ticked = option == selected, single = true) {
                onSelect(option)
                open = false
            }
        }
    }
}

@Composable
private fun Tick(title: String, ticked: Boolean, summary: String? = null, setting: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.clip(Style.shapes.card).background(CarColors.Card)) { TickRow(title, ticked, summary = summary, setting = setting, onClick = onClick) }
}
