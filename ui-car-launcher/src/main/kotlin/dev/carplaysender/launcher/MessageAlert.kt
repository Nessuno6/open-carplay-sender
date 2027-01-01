package dev.carplaysender.launcher

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable

/** What the car screen shows of a new message. Its text is only here if the user wants to see it. */
data class CarMessage(
    /** The notification it came with. */
    val key: String,
    val packageName: String,
    val sender: String,
    /** Name of the group, or null for a conversation with one person. */
    val group: String?,
    val preview: String?,
    /** Empty if the app takes no replies. */
    val replies: List<String>,
    val state: State = State.NEW
) {
    /** One tap sends a reply, so there are none to a message that was neither heard nor seen. */
    val offeredReplies: List<String> get() = when (state) {
        State.NEW -> if (preview != null) replies else emptyList()
        State.SENT -> emptyList()
        else -> replies
    }

    enum class State { NEW, READING, READ, SENT, FAILED }
}

/**
 * A new message, over the top of the content like a heads-up notification. It takes the knob while it
 * is there, so that it can be used without touching; it leaves by itself.
 */
class MessageAlertActivity : CarActivity() {
    override fun onBack() {
        CarLauncher.host.value?.dismissMessage()
    }

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) {
        val state by host.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.message == null) { if (state.message == null) finishAndRemoveTask() }
        state.message?.let { MessageAlert(host, it, catalog?.find(it.packageName)) }
    }
}

@Composable
internal fun MessageAlert(host: CarLauncherHost, message: CarMessage, app: CarApp?) {
    Column(
        Modifier.fillMaxSize().clip(CarDimens.Panel).background(CarColors.Card).border(1.dp, Color.White.copy(alpha = .12f), CarDimens.Panel)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (app != null) Image(app.icon, app.label, Modifier.size(44.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (message.group != null) "${message.sender} · ${message.group}" else message.sender,
                    style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    when (message.state) {
                        CarMessage.State.NEW -> message.preview ?: "New message"
                        CarMessage.State.READING -> "Reading aloud"
                        CarMessage.State.READ -> message.preview ?: "Read"
                        CarMessage.State.SENT -> "Reply sent"
                        CarMessage.State.FAILED -> "That did not work. Please use the phone when parked."
                    },
                    style = OneUi.type.body, color = OneUi.colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (message.state) {
                CarMessage.State.NEW -> Choice("Read aloud", accent = true, host::readMessage)
                CarMessage.State.READING -> Choice("Stop", accent = true, host::dismissMessage)
                CarMessage.State.READ -> Choice("Read again", accent = true, host::readMessage)
                else -> Unit
            }
            for (reply in message.offeredReplies) Choice(reply, accent = false) { host.replyToMessage(reply) }
            if (message.state != CarMessage.State.READING) Choice("Close", accent = false, host::dismissMessage)
        }
    }
}

@Composable
private fun Choice(label: String, accent: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 52.dp).clip(OneUiShapes.Capsule).background(if (accent) OneUi.colors.accent else CarColors.Shortcuts)
            .recoilClickable(RecoilKind.Button, OneUiShapes.Capsule, onClick = onClick).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, style = OneUi.type.button, color = if (accent) Color.White else OneUi.colors.onSurface, maxLines = 1) }
}
