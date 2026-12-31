package dev.carplaysender.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import dev.carplaysender.app.update.UpdateUiState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiAction
import dev.carplaysender.dashboard.oneui.OneUiCapsuleButton
import dev.carplaysender.dashboard.oneui.OneUiCardGroup
import dev.carplaysender.dashboard.oneui.OneUiDimens
import dev.carplaysender.dashboard.oneui.OneUiHeroScaffold
import dev.carplaysender.dashboard.oneui.OneUiListRow
import dev.carplaysender.dashboard.oneui.OneUiSectionLabel
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable
import dev.carplaysender.protocol.api.DiscoveredReceiver
import dev.carplaysender.protocol.api.ProtocolLogEntry
import dev.carplaysender.protocol.api.SessionStage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SenderScreen(
    stage: SessionStage,
    target: Target?,
    showing: String?,
    log: List<ProtocolLogEntry>,
    paired: List<PairedDevice>?,
    receivers: List<DiscoveredReceiver>,
    listenOnlyBluetooth: Boolean,
    updateState: UpdateUiState,
    onGrant: () -> Unit,
    onConnect: (Target) -> Unit,
    onPairNewCar: () -> Unit,
    onListenOnlyBluetooth: (Boolean) -> Unit,
    onStop: () -> Unit,
    onForget: () -> Unit,
    onAppDisplay: () -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onCopyLog: () -> Unit
) {
    var address by rememberSaveable { mutableStateOf("") }
    val copy = OneUiAction(painterResource(R.drawable.oui_fallback_content_copy), "Copy log", onCopyLog)

    fun LazyListScope.controls() {
        if (target != null) {
            item(key = "session") { SessionCard(stage, target, showing, onStop) }
            if (updateState.available != null) {
                item(key = "update-banner") { Box(Modifier.padding(top = 10.dp)) { UpdateCard(updateState, onCheckUpdates, onDownloadUpdate) } }
            }
            item(key = "apps") { Box(Modifier.padding(top = 10.dp)) { OneUiCardGroup { AppDisplayRow(onAppDisplay, showDivider = false) } } }
            return
        }
        if (updateState.available != null) {
            item(key = "update-banner") { UpdateCard(updateState, onCheckUpdates, onDownloadUpdate) }
        }
        if (stage is SessionStage.Error) item(key = "error") {
            OneUiCardGroup { OneUiListRow("Last connection failed", summary = stage.reason, showDivider = false) }
        }
        item(key = "bluetooth") {
            OneUiSectionLabel("Paired over Bluetooth")
            BluetoothCard(paired, onGrant, onConnect, onPairNewCar)
        }
        item(key = "lan") {
            OneUiSectionLabel("On this Wi-Fi network")
            LanCard(receivers, address, { address = it }, onConnect)
        }
        item(key = "forget") {
            Box(Modifier.padding(top = 10.dp)) {
                OneUiCardGroup {
                    AppDisplayRow(onAppDisplay, showDivider = true)
                    OneUiListRow(
                        "Wait for car to connect",
                        summary = "Listen only over Bluetooth; recommended for BMW and Mini",
                        showDivider = true,
                        trailing = {
                            Switch(
                                checked = listenOnlyBluetooth,
                                onCheckedChange = onListenOnlyBluetooth,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = OneUi.colors.accent
                                )
                            )
                        },
                        onClick = { onListenOnlyBluetooth(!listenOnlyBluetooth) }
                    )
                    OneUiListRow("Forget head units", summary = "Pair again the next time you connect", showDivider = false, onClick = onForget)
                }
            }
        }
        if (updateState.available == null) {
            item(key = "updates") {
                OneUiSectionLabel("App updates")
                UpdateCard(updateState, onCheckUpdates, onDownloadUpdate)
            }
        }
    }

    fun LazyListScope.logLines() {
        if (log.isEmpty()) item(key = "log-empty") {
            OneUiCardGroup { OneUiListRow("No activity yet", summary = "Protocol messages appear here once you connect.", showDivider = false) }
        }
        items(log.asReversed()) { entry ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp)) {
                Text(formatHeading(entry), style = OneUi.type.caption, color = OneUi.colors.onSurfaceVariant)
                Text(entry.summary, style = OneUi.type.listSecondary, color = OneUi.colors.onSurface)
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(OneUi.colors.background)) {
        if (maxWidth >= 600.dp) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(
                    Modifier.fillMaxWidth().height(OneUiDimens.ToolbarHeight).padding(start = 24.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("CarPlay Sender", style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface)
                    Text(
                        describe(stage), style = OneUi.type.heroSubtitle, color = OneUi.colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp)
                    )
                    Box(
                        Modifier.size(48.dp).recoilClickable(RecoilKind.Button, CircleShape, onClick = onCopyLog),
                        contentAlignment = Alignment.Center
                    ) { Icon(copy.icon, copy.label, tint = OneUi.colors.onSurface, modifier = Modifier.size(24.dp)) }
                }
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 24.dp)) { controls() }
                    LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(bottom = 24.dp)) {
                        item(key = "log-label") { OneUiSectionLabel("Protocol log") }
                        logLines()
                    }
                }
            }
        } else {
            OneUiHeroScaffold(
                title = "CarPlay Sender",
                subtitle = describe(stage),
                actions = listOf(copy),
                upIcon = painterResource(R.drawable.oui_fallback_expand_less)
            ) {
                controls()
                item(key = "log-label") { OneUiSectionLabel("Protocol log") }
                logLines()
            }
        }
    }
}

@Composable
private fun AppDisplayRow(onClick: () -> Unit, showDivider: Boolean) = OneUiListRow(
    "Car screen preview", summary = "Try the launcher and your apps here, without a car", showDivider = showDivider, onClick = onClick
)

@Composable
private fun UpdateCard(
    state: UpdateUiState,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit
) {
    val versionBadge = if (state.isBeta) "v${state.currentVersion} · Beta" else "v${state.currentVersion}"
    val avail = state.available
    OneUiCardGroup {
        if (avail != null) {
            val newLabel = if (avail.isBeta) "v${avail.versionName} (Beta)" else "v${avail.versionName}"
            OneUiListRow(
                title = "Update available: $newLabel",
                summary = "Installed: $versionBadge · Checks automatically every 24h",
                showDivider = avail.notes.isNotBlank()
            )
            if (avail.notes.isNotBlank()) {
                Text(
                    text = avail.notes.take(400),
                    style = OneUi.type.body,
                    color = OneUi.colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
            val progress = state.downloadProgress
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    color = OneUi.colors.accent
                )
            }
            state.error?.let { err ->
                Text(err, style = OneUi.type.caption, color = Color(0xFFFF6B6B), modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            state.statusMessage?.let { msg ->
                if (state.error == null) {
                    Text(msg, style = OneUi.type.caption, color = OneUi.colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
            }
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
                val label = when {
                    progress != null -> "Downloading ${(progress * 100).toInt()}%"
                    state.downloadedApkPath != null -> "Install $newLabel"
                    else -> "Download & install $newLabel"
                }
                OneUiCapsuleButton(label, Modifier.fillMaxWidth(), enabled = progress == null, onClick = onDownloadUpdate)
            }
        } else {
            val summary = state.error
                ?: state.statusMessage
                ?: if (state.lastCheckedMs > 0L) {
                    val fmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(state.lastCheckedMs))
                    "Checked $fmt · Auto-checks every 24h"
                } else {
                    "Auto-checks GitHub releases every 24h"
                }
            OneUiListRow(
                title = if (state.checking) "Checking for updates…" else "Check for updates",
                value = versionBadge,
                summary = summary,
                showDivider = false,
                onClick = if (state.checking) null else onCheckUpdates
            )
        }
    }
}

@Composable
private fun SessionCard(stage: SessionStage, target: Target, showing: String?, onStop: () -> Unit) {
    OneUiCardGroup {
        OneUiListRow(target.name, summary = describe(stage), leadingIcon = painterResource(R.drawable.oui_list_ic_car), leadingCircleColor = OneUi.colors.accent)
        if (stage is SessionStage.Streaming) {
            if (showing != null) OneUiListRow("Showing", value = showing)
            OneUiListRow("Display", value = "${stage.display.widthPixels} × ${stage.display.heightPixels}, up to ${stage.display.maxFps} fps")
            OneUiListRow("Sending", value = "%.0f fps, %d kbps, %d dropped".format(stage.videoFps, stage.videoBitrateKbps, stage.droppedFrames))
        } else if (target is Target.PairNewCar && stage is SessionStage.BluetoothIap2) {
            OneUiListRow(
                "Pair from the car's screen",
                summary = "Open \"Connect new device\" -> Apple CarPlay on the head unit while this phone is discoverable."
            )
        } else if (target is Target.Bluetooth && stage is SessionStage.BluetoothIap2) {
            OneUiListRow("Start wireless CarPlay on the head unit", summary = "It connects to this phone over Bluetooth, then Wi-Fi.")
        }
        Box(Modifier.fillMaxWidth().padding(16.dp)) { OneUiCapsuleButton("Disconnect", Modifier.fillMaxWidth(), onClick = onStop) }
    }
}

@Composable
private fun BluetoothCard(
    paired: List<PairedDevice>?,
    onGrant: () -> Unit,
    onConnect: (Target) -> Unit,
    onPairNewCar: () -> Unit
) {
    OneUiCardGroup {
        when {
            paired == null -> OneUiListRow(
                "Allow nearby devices", summary = "Needed to reach head units over Bluetooth and Wi-Fi.", showDivider = false, onClick = onGrant
            )
            else -> {
                if (paired.isEmpty()) {
                    OneUiListRow("No paired devices", summary = "Use \"Pair a new car\" below or pair in Android's Bluetooth settings.", showDivider = true)
                } else {
                    paired.forEach { device ->
                        OneUiListRow(
                            device.name,
                            value = if (device.isHeadUnit) "CarPlay head unit" else null,
                            leadingIcon = painterResource(R.drawable.oui_ic_audio_bluetooth),
                            showDivider = true,
                            onClick = { onConnect(Target.Bluetooth(device.name, device.address)) }
                        )
                    }
                }
                OneUiListRow(
                    "Pair a new car",
                    summary = "Make this phone discoverable as a CarPlay device",
                    leadingIcon = painterResource(R.drawable.oui_list_ic_car),
                    leadingCircleColor = OneUi.colors.accent,
                    showDivider = false,
                    onClick = onPairNewCar
                )
            }
        }
    }
}

@Composable
private fun LanCard(receivers: List<DiscoveredReceiver>, address: String, onAddress: (String) -> Unit, onConnect: (Target) -> Unit) {
    val typed = parseAddress(address)
    OneUiCardGroup {
        receivers.forEach { receiver ->
            OneUiListRow(
                receiver.name, summary = "${receiver.host}:${receiver.port}",
                leadingIcon = painterResource(R.drawable.oui_quick_panel_icon_wifi),
                onClick = { onConnect(Target.Lan(receiver.name, receiver.host, receiver.port)) }
            )
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicTextField(
                value = address,
                onValueChange = onAddress,
                singleLine = true,
                textStyle = OneUi.type.listPrimary.copy(color = OneUi.colors.onSurface),
                cursorBrush = SolidColor(OneUi.colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { typed?.let(onConnect) }),
                modifier = Modifier.weight(1f).semantics { contentDescription = "Head unit address" },
                decorationBox = { field ->
                    Box(
                        Modifier.height(48.dp).clip(CircleShape).background(OneUi.colors.surfaceContainer).padding(horizontal = 18.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (address.isEmpty()) Text("Address, such as 192.168.1.20", style = OneUi.type.body, color = OneUi.colors.onSurfaceVariant, maxLines = 1)
                        field()
                    }
                }
            )
            OneUiCapsuleButton("Connect", enabled = typed != null) { typed?.let(onConnect) }
        }
    }
}

/** Accepts "host" or "host:port"; the usual AirPlay port is 7000. */
internal fun parseAddress(text: String): Target.Lan? {
    val parts = text.trim().split(":")
    val host = parts[0]
    if (host.isEmpty() || parts.size > 2 || host.any { it.isWhitespace() || it == '/' }) return null
    val port = if (parts.size == 2) parts[1].toIntOrNull() ?: return null else 7000
    return if (port in 1..65535) Target.Lan(host, host, port) else null
}

private fun formatHeading(entry: ProtocolLogEntry): String {
    val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(entry.timestampMs))
    val arrow = when (entry.direction) {
        ProtocolLogEntry.Direction.TX -> "sent"
        ProtocolLogEntry.Direction.RX -> "received"
        ProtocolLogEntry.Direction.INTERNAL -> "info"
    }
    return "$time  ${entry.layer}  $arrow"
}

internal fun formatLine(entry: ProtocolLogEntry): String = "${formatHeading(entry)}  ${entry.summary}"
