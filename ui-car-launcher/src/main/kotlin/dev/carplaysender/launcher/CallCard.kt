package dev.carplaysender.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.AppIcon
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable
import kotlinx.coroutines.delay

/** A phone call, as the car screen shows it. */
data class CarCall(
    /** Name or number. */
    val who: String,
    val state: State,
    /** When it was answered, by [System.currentTimeMillis]; 0 before that. */
    val sinceMs: Long = 0,
    val muted: Boolean = false
) {
    enum class State { INCOMING, DIALING, ACTIVE, ON_HOLD }

    fun describe(nowMs: Long): String = when (state) {
        State.INCOMING -> "Incoming call"
        State.DIALING -> "Calling…"
        State.ON_HOLD -> "On hold"
        State.ACTIVE -> if (muted) "${duration(nowMs)} · Muted" else duration(nowMs)
    }

    /** Short enough for the sidebar. */
    fun duration(nowMs: Long): String {
        if (sinceMs <= 0) return "0:00"
        val seconds = ((nowMs - sinceMs) / 1000).coerceAtLeast(0)
        return if (seconds < 3600) "%d:%02d".format(seconds / 60, seconds % 60)
        else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    }
}

// Measured from One UI's own call pop-up; Material gets darker ones, on which white is easier to read.
private val CallGreen: Color @Composable get() = if (Style.expressive) Color(0xFF0E8040) else Color(0xFF42B885)
private val CallRed: Color @Composable get() = if (Style.expressive) Color(0xFFD1302B) else Color(0xFFDC5B55)

// INFERRED: dark enough for small white text.
private val PillGreen = Color(0xFF0E8040)

/** Who calls, over the top of the content. It can be left for another app during the call; the sidebar brings it back. */
class CallActivity : CarActivity() {
    override fun onBack() {
        if (CarLauncher.host.value?.state?.value?.call?.state != CarCall.State.INCOMING) finishAndRemoveTask()
    }

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) {
        val state by host.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.call == null) { if (state.call == null) finishAndRemoveTask() }
        state.call?.let { CallCard(host, it) }
    }
}

@Composable
internal fun everySecond(): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(1000 - System.currentTimeMillis() % 1000)
            value = System.currentTimeMillis()
        }
    }
    return now
}

/** Like One UI's small pop-up for calls: who it is on top, below it green on the left and red on the right. */
@Composable
internal fun CallCard(host: CarLauncherHost, call: CarCall) {
    Column(
        Modifier.fillMaxSize().clip(CarDimens.Panel).background(CarColors.Card).border(1.dp, CarColors.Rim, CarDimens.Panel)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(46.dp).clip(CircleShape).background(CarColors.Shortcuts), contentAlignment = Alignment.Center) {
                val initial = call.who.firstOrNull { it.isLetter() }?.uppercase()
                if (initial != null) Text(initial, style = Style.type.toolbarTitle, color = Style.colors.onSurface)
                else Icon(AppIcon.CALL.painter(), null, Modifier.size(22.dp), tint = Style.colors.onSurface)
            }
            Column(Modifier.weight(1f)) {
                Text(call.who, style = Style.type.toolbarTitle, color = Style.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(call.describe(everySecond()), style = Style.type.body, color = Style.colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            when (call.state) {
                CarCall.State.INCOMING -> RoundButton("Answer", CallGreen, hangUp = false, host::answerCall)
                CarCall.State.ACTIVE -> Box(
                    Modifier.height(BUTTON).clip(Style.shapes.capsule).background(if (call.muted) Style.colors.accent else CarColors.Shortcuts)
                        .pressable(RecoilKind.Button, Style.shapes.capsule, onClick = host::muteCall).padding(horizontal = 30.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (call.muted) "Unmute" else "Mute", style = Style.type.button, color = if (call.muted) Style.onAccent else Style.colors.onSurface, maxLines = 1)
                }
                else -> Spacer(Modifier)
            }
            RoundButton(if (call.state == CarCall.State.INCOMING) "Decline" else "Hang up", CallRed, hangUp = true, host::endCall)
        }
    }
}

private val BUTTON = 54.dp

@Composable
private fun RoundButton(label: String, color: Color, hangUp: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(BUTTON).clip(CircleShape).background(color).pressable(RecoilKind.Button, CircleShape, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(AppIcon.CALL.painter(), label, Modifier.size(28.dp).rotate(if (hangUp) 135f else 0f), tint = Color.White) }
}

/** In place of the clock during a call. Opens the call's card. */
@Composable
internal fun CallPill(call: CarCall, onClick: () -> Unit) {
    Column(
        Modifier.clip(Style.shapes.tile).background(PillGreen).pressable(RecoilKind.Button, Style.shapes.tile, onClick = onClick)
            .semantics { contentDescription = "Call with ${call.who}" }.padding(horizontal = 10.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(AppIcon.CALL.painter(), null, Modifier.size(18.dp), tint = Color.White)
        Text(if (call.state == CarCall.State.ACTIVE) call.duration(everySecond()) else "Call", style = Style.type.button, color = Color.White, maxLines = 1)
    }
}
