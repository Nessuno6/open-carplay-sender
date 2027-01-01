package dev.carplaysender.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiCapsuleButton
import dev.carplaysender.dashboard.oneui.OneUiCardGroup
import dev.carplaysender.dashboard.oneui.OneUiListRow
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.launcher.CarPreferences

/** Everything about messages on the car screen, in the phone app's settings. */
@Composable
internal fun MessagesCard() {
    val context = LocalContext.current
    val preferences = CarPreferences.get(context)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(CarMessages.isAllowed(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = CarMessages.isAllowed(context) } // may come back from Android's settings

    OneUiCardGroup {
        SwitchRow(
            "Show messages in the car",
            if (settings.messages && !allowed) "Waiting for notification access" else "New messages appear on the car screen and can be read aloud",
            settings.messages, divider = settings.messages
        ) { on ->
            preferences.update { it.copy(messages = on) }
            if (on && !allowed) openAccessSettings(context)
        }
        if (settings.messages) {
            if (!allowed) {
                OneUiListRow(
                    "Allow notification access",
                    summary = "Android lets the app see all notifications with this. It looks only at messages, and keeps and sends nothing. " +
                        "If the switch is greyed out, open App info, tap the three dots and choose Allow restricted settings.",
                    showDivider = true,
                    onClick = { openAccessSettings(context) }
                )
            }
            SwitchRow("Group chats", "Also show messages from groups", settings.groupMessages) { on -> preferences.update { it.copy(groupMessages = on) } }
            SwitchRow("Show the first line", "Passengers can see it too", settings.messagePreview) { on -> preferences.update { it.copy(messagePreview = on) } }
            QuickReplies(settings.replies) { replies -> preferences.update { it.copy(replies = replies) } }
        }
    }
}

private fun openAccessSettings(context: Context) {
    val own = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(context, MessageListener::class.java).flattenToString())
    runCatching { context.startActivity(own) }
        .recoverCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        .onFailure { Toast.makeText(context, "Allow notification access for this app in Android's settings", Toast.LENGTH_LONG).show() }
}

@Composable
private fun QuickReplies(replies: List<String>, onSave: (List<String>) -> Unit) {
    val saved = replies.joinToString("\n")
    var draft by rememberSaveable(saved) { mutableStateOf(saved) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text("Quick replies", style = OneUi.type.listPrimary, color = OneUi.colors.onSurface)
        Text("One per line, sent exactly as written", style = OneUi.type.listSecondary, color = OneUi.colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
        Box(Modifier.fillMaxWidth().clip(OneUiShapes.TileSmall).background(OneUi.colors.surfaceContainer).padding(horizontal = 16.dp, vertical = 12.dp)) {
            BasicTextField(
                value = draft, onValueChange = { draft = it },
                textStyle = OneUi.type.listPrimary.copy(color = OneUi.colors.onSurface), cursorBrush = SolidColor(OneUi.colors.accent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Quick replies, one per line" }
            )
        }
        if (draft != saved) {
            OneUiCapsuleButton("Save", Modifier.padding(top = 10.dp)) {
                onSave(draft.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(CarPreferences.MOST_REPLIES))
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, divider: Boolean = true, onChange: (Boolean) -> Unit) {
    OneUiListRow(
        title, summary = summary, showDivider = divider,
        trailing = {
            Switch(checked, onChange, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = OneUi.colors.accent))
        },
        onClick = { onChange(!checked) }
    )
}
