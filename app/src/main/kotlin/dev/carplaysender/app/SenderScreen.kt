package dev.carplaysender.app

import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.carplaysender.launcher.Assistants
import dev.carplaysender.dashboard.style.AppIcon
import dev.carplaysender.dashboard.style.Waiting
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.carplaysender.app.update.UpdateUiState
import dev.carplaysender.protocol.api.DiscoveredReceiver
import dev.carplaysender.protocol.api.ProtocolLogEntry
import dev.carplaysender.protocol.api.SessionStage
import dev.carplaysender.shizuku.ShizukuState
import dev.carplaysender.transport.LastConnectedVehicle
import dev.chrisbanes.haze.HazeState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Date
import java.util.Locale
import dev.carplaysender.dashboard.oneui.OneUiAction
import dev.carplaysender.dashboard.oneui.OneUiDimens
import dev.carplaysender.dashboard.oneui.OneUiFloatingBottomBar
import dev.carplaysender.dashboard.oneui.OneUiHeroScaffold
import dev.carplaysender.dashboard.oneui.OneUiNavIconMotion
import dev.carplaysender.dashboard.oneui.OneUiNavItem
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.ActionButton
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.Destination
import dev.carplaysender.dashboard.style.ExpressiveShell
import dev.carplaysender.dashboard.style.ListRow
import dev.carplaysender.dashboard.style.OnOff
import dev.carplaysender.dashboard.style.ProgressLine
import dev.carplaysender.dashboard.style.QuietButton
import dev.carplaysender.dashboard.style.SectionLabel
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

/** Top-level destinations in Left -> Centre -> Right order. */
internal enum class SenderTab { Last, Cars, Settings }

@Composable
fun SenderScreen(
    stage: SessionStage,
    target: Target?,
    showing: String?,
    lastVehicle: LastConnectedVehicle?,
    /** Not its value, because every new line would draw the whole screen again. */
    log: StateFlow<RecentLog>,
    lastCrashSummary: String?,
    paired: List<PairedDevice>?,
    receivers: List<DiscoveredReceiver>,
    listenOnlyBluetooth: Boolean,
    phoneBluetoothAddress: String?,
    updateState: UpdateUiState,
    shizukuState: ShizukuState,
    onRequestShizuku: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onRecheckShizuku: () -> Unit,
    onGrant: () -> Unit,
    onConnect: (Target) -> Unit,
    onPairNewCar: () -> Unit,
    onListenOnlyBluetooth: (Boolean) -> Unit,
    onPhoneBluetoothAddress: (String) -> Unit,
    onStop: () -> Unit,
    onForget: () -> Unit,
    onAppDisplay: () -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onCopyLog: () -> Unit,
    onShareLogs: () -> Unit,
    onClearLogs: () -> Unit,
    autoConnect: Boolean,
    onAutoConnect: (Boolean) -> Unit,
    saveLogs: Boolean,
    onSaveLogs: (Boolean) -> Unit,
    onReportProblem: () -> Unit,
    onShowGuide: () -> Unit,
    onTestCall: suspend () -> Int?
) {
    var address by rememberSaveable { mutableStateOf("") }
    var btMacDraft by rememberSaveable(phoneBluetoothAddress) { mutableStateOf(phoneBluetoothAddress.orEmpty()) }
    var selectedTabIndex by rememberSaveable {
        mutableIntStateOf(if (target != null || lastVehicle != null) SenderTab.Last.ordinal else SenderTab.Cars.ordinal)
    }
    var confirmReport by rememberSaveable { mutableStateOf(false) }
    val selectedTab = SenderTab.entries[selectedTabIndex.coerceIn(0, SenderTab.entries.lastIndex)]
    val scope = rememberCoroutineScope()
    val hazeState = remember { HazeState() }
    val lastListState = rememberLazyListState()
    val carsListState = rememberLazyListState()
    val settingsListState = rememberLazyListState()
    val activeListState = when (selectedTab) {
        SenderTab.Last -> lastListState
        SenderTab.Cars -> carsListState
        SenderTab.Settings -> settingsListState
    }

    val copy = OneUiAction(AppIcon.COPY.painter(), "Copy log", onCopyLog)
    val navItems = listOf(
        Destination("Last car", AppIcon.HISTORY, badge = false) to OneUiNavIconMotion.Pop,
        Destination("Cars", AppIcon.CAR, badge = false) to OneUiNavIconMotion.DirectionalNudge,
        Destination("Settings", AppIcon.SETTINGS, badge = updateState.available != null || shizukuState !is ShizukuState.Ready) to OneUiNavIconMotion.Rotate
    )
    val destinations = navItems.map { it.first }
    val context = LocalContext.current
    val assistants = remember { Assistants.installed(context) }
    val oneUiItems = navItems.map { (it, motion) -> OneUiNavItem(label = it.label, icon = it.icon.painter(), iconMotion = motion, badgeDot = it.badge) }

    fun selectTab(index: Int) {
        if (index == selectedTabIndex) {
            scope.launch { activeListState.animateScrollToItem(0) }
        } else {
            selectedTabIndex = index
        }
    }

    val heroTitle = when (selectedTab) {
        // In Material the card below shows the name large enough.
        SenderTab.Last -> if (Style.expressive) "Last car" else target?.name ?: lastVehicle?.name ?: "Last vehicle"
        SenderTab.Cars -> "Cars"
        SenderTab.Settings -> "Settings"
    }
    val heroSubtitle = when (selectedTab) {
        SenderTab.Last -> when {
            target != null -> describe(stage)
            lastVehicle != null -> "${vehicleChannelLabel(lastVehicle.kind)} · Last connected"
            else -> "No recent vehicle"
        }
        SenderTab.Cars -> when {
            target != null -> "${target.name} · ${describe(stage)}"
            paired == null -> "Bluetooth & Wi-Fi"
            else -> "${paired.size} paired · ${receivers.size} on Wi-Fi"
        }
        SenderTab.Settings -> when {
            updateState.available != null -> "Update v${updateState.available.versionName} available"
            updateState.isBeta -> "v${updateState.currentVersion} · Beta"
            else -> "v${updateState.currentVersion}"
        }
    }
    val tabActions = if (selectedTab == SenderTab.Settings) listOf(copy) else emptyList()

    // Read only where the lines are listed. Many come at once, more than anyone can read.
    val shownLog = remember(log) { log.transform { emit(it); delay(LOG_EVERY_MS) } }.collectAsStateWithLifecycle(log.value)

    fun LazyListScope.logLines() {
        val lines = shownLog.value
        if (lines.entries.isEmpty()) item(key = "log-empty") {
            CardGroup { ListRow("No activity yet", summary = "Protocol messages appear here once you connect.", showDivider = false) }
        }
        items(lines.entries.size, key = lines::numberFromNewest, contentType = { "log" }) { index ->
            val entry = lines.fromNewest(index)
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 5.dp)) {
                Text(formatHeading(entry), style = Style.type.caption, color = Style.colors.onSurfaceVariant)
                Text(entry.summary, style = Style.type.listSecondary, color = Style.colors.onSurface)
            }
        }
    }

    fun LazyListScope.lastVehicleTabContent() {
        if (shizukuState !is ShizukuState.Ready) {
            item(key = "last-shizuku") {
                Box(Modifier.padding(bottom = 10.dp)) {
                    ShizukuBannerCard(shizukuState, onRequestShizuku, onOpenShizukuApp, onRecheckShizuku)
                }
            }
        }
        if (target != null) {
            item(key = "session") { SessionCard(stage, target, showing, onStop) }
            if (updateState.available != null) {
                item(key = "update-banner") {
                    Box(Modifier.padding(top = 10.dp)) { UpdateCard(updateState, onCheckUpdates, onDownloadUpdate) }
                }
            }
            item(key = "last-quick") {
                Box(Modifier.padding(top = 10.dp)) {
                    CardGroup { AppDisplayRow(onAppDisplay, showDivider = false) }
                }
            }
            return
        }
        if (stage is SessionStage.Error) {
            item(key = "last-error") {
                Box(Modifier.padding(bottom = 10.dp)) {
                    CardGroup { ListRow("Last connection failed", summary = stage.reason, showDivider = false) }
                }
            }
        }
        if (lastVehicle != null) {
            item(key = "last-vehicle-card") {
                LastVehicleCard(lastVehicle) { onConnect(lastVehicle.toTarget()) }
            }
            item(key = "last-shortcuts") {
                Box(Modifier.padding(top = 10.dp)) {
                    CardGroup {
                        ListRow(
                            "Browse all cars",
                            summary = "Pick another paired car, pair a new one, or enter an address",
                            showDivider = true,
                            onClick = { selectTab(SenderTab.Cars.ordinal) }
                        )
                        AppDisplayRow(onAppDisplay, showDivider = false)
                    }
                }
            }
        } else {
            item(key = "last-empty") {
                CardGroup {
                    ListRow(
                        "No vehicle connected yet",
                        summary = "Once you connect to a car or receiver, it will stay here for one-tap reconnect.",
                        // ONEUI-FALLBACK: history
                        leadingIcon = AppIcon.HISTORY.painter(),
                        leadingCircleColor = Style.colors.accent,
                        showDivider = false
                    )
                    Box(Modifier.fillMaxWidth().padding(16.dp)) {
                        ActionButton("Find a car", Modifier.fillMaxWidth()) { selectTab(SenderTab.Cars.ordinal) }
                    }
                }
            }
            item(key = "last-empty-preview") {
                Box(Modifier.padding(top = 10.dp)) {
                    CardGroup { AppDisplayRow(onAppDisplay, showDivider = false) }
                }
            }
        }
    }

    fun LazyListScope.carsTabContent() {
        if (shizukuState !is ShizukuState.Ready) {
            item(key = "cars-shizuku") {
                Box(Modifier.padding(bottom = 10.dp)) {
                    ShizukuBannerCard(shizukuState, onRequestShizuku, onOpenShizukuApp, onRecheckShizuku)
                }
            }
        }
        if (target != null) {
            item(key = "cars-session") { SessionCard(stage, target, showing, onStop) }
        } else if (stage is SessionStage.Error) {
            item(key = "cars-error") {
                CardGroup { ListRow("Last connection failed", summary = stage.reason, showDivider = false) }
            }
        }
        item(key = "bluetooth") {
            SectionLabel("Paired over Bluetooth")
            BluetoothCard(paired, onGrant, onConnect, onPairNewCar)
        }
        item(key = "lan") {
            SectionLabel("On this Wi-Fi network")
            LanCard(receivers, address, { address = it }, onConnect)
        }
    }

    fun LazyListScope.settingsTabContent(includeLog: Boolean) {
        item(key = "settings-guide") {
            SectionLabel("Help")
            CardGroup { ListRow("How to use", summary = "Connect your car for the first time", showDivider = false, onClick = onShowGuide) }
        }
        item(key = "settings-shizuku") {
            SectionLabel("Shizuku")
            ShizukuSettingsCard(shizukuState, onRequestShizuku, onOpenShizukuApp, onRecheckShizuku)
        }
        item(key = "settings-connection") {
            SectionLabel("Connection")
            CardGroup {
                ListRow(
                    "Connect automatically",
                    summary = "Start CarPlay when a car you have used before connects over Bluetooth",
                    showDivider = true,
                    trailing = {
                        OnOff(autoConnect, onAutoConnect)
                    },
                    onClick = { onAutoConnect(!autoConnect) }
                )
                ListRow(
                    "Wait for car to connect",
                    summary = "Listen only over Bluetooth; recommended for BMW and Mini",
                    showDivider = true,
                    trailing = {
                        OnOff(listenOnlyBluetooth, onListenOnlyBluetooth)
                    },
                    onClick = { onListenOnlyBluetooth(!listenOnlyBluetooth) }
                )
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
                    Text("Phone Bluetooth address", style = Style.type.listPrimary, color = Style.colors.onSurface)
                    Text(
                        if (phoneBluetoothAddress != null) {
                            "Saved: $phoneBluetoothAddress · Used for BMW/Mini wireless handoff"
                        } else {
                            "Auto-detected via Shizuku, or copy from Phone Settings -> About phone -> Status information"
                        },
                        style = Style.type.listSecondary,
                        color = Style.colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BasicTextField(
                            value = btMacDraft,
                            onValueChange = { btMacDraft = it },
                            singleLine = true,
                            textStyle = Style.type.listPrimary.copy(color = Style.colors.onSurface),
                            cursorBrush = SolidColor(Style.colors.accent),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { onPhoneBluetoothAddress(btMacDraft) }),
                            modifier = Modifier.weight(1f).semantics { contentDescription = "Phone Bluetooth MAC address" },
                            decorationBox = { field ->
                                Box(
                                    Modifier.height(44.dp).clip(CircleShape).background(Style.colors.surfaceContainer).padding(horizontal = 16.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (btMacDraft.isEmpty()) {
                                        Text("AA:BB:CC:DD:EE:FF", style = Style.type.body, color = Style.colors.onSurfaceVariant, maxLines = 1)
                                    }
                                    field()
                                }
                            }
                        )
                        ActionButton("Save", main = false) { onPhoneBluetoothAddress(btMacDraft) }
                    }
                }
                if (!Style.expressive) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(Style.colors.divider))
                ListRow("Forget head units", summary = "Pair again the next time you connect", showDivider = false, onClick = onForget)
            }
        }
        item(key = "settings-appearance") {
            SectionLabel("Appearance")
            AppearanceCard()
            Spacer(Modifier.height(12.dp))
            AppIconCard()
            Spacer(Modifier.height(12.dp))
            WeatherSetting()
        }
        if (assistants.isNotEmpty()) item(key = "settings-assistant") {
            SectionLabel("Assistant")
            if (assistants.size > 1) {
                AssistantCard(assistants)
                Spacer(Modifier.height(12.dp))
            }
            AssistantMicrophoneCard()
        }
        item(key = "settings-sound") {
            SectionLabel("Sound")
            NotificationSoundCard()
        }
        item(key = "settings-keyboard") {
            SectionLabel("Keyboard")
            KeyboardCard()
        }
        item(key = "settings-messages") {
            SectionLabel("Messages")
            MessagesCard()
        }
        item(key = "settings-combos") {
            SectionLabel("App combinations")
            CombosCard()
        }
        item(key = "settings-preview") {
            SectionLabel("Preview")
            CardGroup { AppDisplayRow(onAppDisplay, showDivider = false) }
        }
        item(key = "settings-updates") {
            SectionLabel("App updates")
            UpdateCard(updateState, onCheckUpdates, onDownloadUpdate)
        }
        item(key = "settings-diagnostics") {
            SectionLabel("Diagnostics")
            CardGroup {
                ListRow(
                    title = "Save logs",
                    summary = if (saveLogs) {
                        "Session and crash logs are kept on this phone"
                    } else {
                        "New logs are lost when the app closes, and crashes are not recorded"
                    },
                    showDivider = true,
                    trailing = {
                        OnOff(saveLogs, onSaveLogs)
                    },
                    onClick = { onSaveLogs(!saveLogs) }
                )
                ListRow(
                    title = "Report a problem",
                    summary = "Open a GitHub issue and attach a cleaned log",
                    showDivider = true,
                    onClick = { confirmReport = true }
                )
                if (lastCrashSummary != null) {
                    ListRow(
                        title = "Crash log saved",
                        summary = lastCrashSummary,
                        showDivider = true,
                        onClick = onShareLogs
                    )
                }
                ListRow(
                    title = "Share logs",
                    summary = "Send a cleaned text file with another app",
                    showDivider = true,
                    onClick = onShareLogs
                )
                ListRow(
                    title = "Copy logs",
                    summary = "Copy the cleaned session and crash log to the clipboard",
                    showDivider = true,
                    onClick = onCopyLog
                )
                ListRow(
                    title = "Clear saved logs",
                    summary = "Delete persisted session and crash logs",
                    showDivider = false,
                    onClick = onClearLogs
                )
            }
        }
        item(key = "settings-call-test") {
            SectionLabel("Normal calls over CarPlay")
            CallTestCard(onTestCall)
        }
        if (includeLog) {
            item(key = "settings-log-label") { SectionLabel("Protocol log") }
            logLines()
        }
    }

    fun LazyListScope.currentTabContent(includeLogInSettings: Boolean) {
        when (selectedTab) {
            SenderTab.Last -> lastVehicleTabContent()
            SenderTab.Cars -> carsTabContent()
            SenderTab.Settings -> settingsTabContent(includeLog = includeLogInSettings)
        }
    }

    if (confirmReport) {
        ReportProblemDialog(
            saveLogs = saveLogs,
            onDismiss = { confirmReport = false },
            onShare = {
                confirmReport = false
                onShareLogs()
            },
            onOpenGitHub = {
                confirmReport = false
                onReportProblem()
            }
        )
    }

    if (Style.expressive) {
        return ExpressiveShell(
            heroTitle, heroSubtitle, destinations, selectedTab.ordinal, ::selectTab, activeListState,
            actions = {
                if (selectedTab == SenderTab.Settings) IconButton(onCopyLog) { Icon(copy.icon, copy.label, Modifier.size(24.dp)) }
            },
            side = {
                item(key = "wide-log-label") { SectionLabel("Protocol log") }
                logLines()
            },
            content = { sideShown -> currentTabContent(includeLogInSettings = !sideShown) }
        )
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Style.colors.background)) {
        if (maxWidth >= 600.dp) {
            val expanded = maxWidth >= 840.dp
            Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                OneUiNavigationSideRail(
                    items = oneUiItems,
                    selectedIndex = selectedTab.ordinal,
                    expanded = expanded,
                    onSelect = ::selectTab,
                )
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Row(
                        Modifier.fillMaxWidth().height(OneUiDimens.ToolbarHeight).padding(start = 16.dp, end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(heroTitle, style = Style.type.toolbarTitle, color = Style.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            heroSubtitle,
                            style = Style.type.heroSubtitle,
                            color = Style.colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = 12.dp)
                        )
                        if (expanded || selectedTab == SenderTab.Settings) {
                            Box(
                                Modifier.size(48.dp).pressable(RecoilKind.Button, CircleShape, onClick = onCopyLog),
                                contentAlignment = Alignment.Center
                            ) { Icon(copy.icon, copy.label, tint = Style.colors.onSurface, modifier = Modifier.size(24.dp)) }
                        }
                    }
                    if (expanded) {
                        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            LazyColumn(
                                state = activeListState,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentPadding = PaddingValues(bottom = 24.dp)
                            ) { currentTabContent(includeLogInSettings = false) }
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentPadding = PaddingValues(bottom = 24.dp)
                            ) {
                                item(key = "wide-log-label") { SectionLabel("Protocol log") }
                                logLines()
                            }
                        }
                    } else {
                        LazyColumn(
                            state = activeListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, bottom = 24.dp)
                        ) { currentTabContent(includeLogInSettings = true) }
                    }
                }
            }
        } else {
            OneUiHeroScaffold(
                title = heroTitle,
                subtitle = heroSubtitle,
                actions = tabActions,
                upIcon = AppIcon.UP.painter(),
                hazeState = hazeState,
                listState = activeListState,
                bottomBar = { barModifier ->
                    OneUiFloatingBottomBar(
                        items = oneUiItems,
                        selectedIndex = selectedTab.ordinal,
                        onSelect = ::selectTab,
                        hazeState = hazeState,
                        modifier = barModifier,
                        itemWidth = 84.dp,
                    )
                },
            ) {
                currentTabContent(includeLogInSettings = true)
            }
        }
    }
}

@Composable
private fun ReportProblemDialog(saveLogs: Boolean, onDismiss: () -> Unit, onShare: () -> Unit, onOpenGitHub: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Style.colors.surface,
        titleContentColor = Style.colors.onSurface,
        textContentColor = Style.colors.onSurfaceVariant,
        title = { Text("Report a problem") },
        text = {
            Text(
                "A log file is saved to Downloads and GitHub opens. Attach the file there and describe what happened.\n\n" +
                    "GitHub issues are public. Names, hardware addresses and IDs are removed from the log, " +
                    "but please look through it first." +
                    if (saveLogs) "" else "\n\nSave logs is off, so only recent activity is included."
            )
        },
        confirmButton = { QuietButton("Open GitHub", onClick = onOpenGitHub) },
        dismissButton = {
            Row {
                QuietButton("Cancel", onClick = onDismiss)
                QuietButton("Share instead", onClick = onShare)
            }
        }
    )
}

/** Adaptive left navigation rail/drawer for medium (>=600dp) and expanded (>=840dp) widths (references/09 §2). */
@Composable
private fun OneUiNavigationSideRail(
    items: List<OneUiNavItem>,
    selectedIndex: Int,
    expanded: Boolean,
    onSelect: (Int) -> Unit,
) {
    val c = Style.colors
    val railWidth = if (expanded) 220.dp else 88.dp
    Column(
        Modifier
            .width(railWidth)
            .fillMaxHeight()
            .background(c.background)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (expanded) {
            Text(
                "DriveBeam",
                style = Style.type.toolbarTitle,
                color = c.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }
        items.forEachIndexed { index, item ->
            val selected = index == selectedIndex
            val shape = RoundedCornerShape(16.dp)
            if (expanded) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(shape)
                        .then(if (selected) Modifier.background(c.selectedCapsule, shape) else Modifier)
                        .pressable(RecoilKind.Button, shape, role = Role.Tab) { onSelect(index) }
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            if (selected) item.selectedIcon else item.icon,
                            contentDescription = null,
                            tint = c.onSurface,
                            modifier = Modifier.size(OneUiDimens.IconSize)
                        )
                        if (item.badgeDot) {
                            Box(Modifier.offset(x = 3.dp, y = (-1).dp).size(6.dp).background(c.accent, CircleShape))
                        }
                    }
                    Text(
                        item.label,
                        style = Style.type.listPrimary.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                        color = c.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(shape)
                        .then(if (selected) Modifier.background(c.selectedCapsule, shape) else Modifier)
                        .pressable(RecoilKind.Button, shape, role = Role.Tab) { onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            if (selected) item.selectedIcon else item.icon,
                            contentDescription = null,
                            tint = c.onSurface,
                            modifier = Modifier.size(OneUiDimens.IconSize)
                        )
                        if (item.badgeDot) {
                            Box(Modifier.offset(x = 3.dp, y = (-1).dp).size(6.dp).background(c.accent, CircleShape))
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        item.label,
                        style = Style.type.navLabel.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal),
                        color = c.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun LastVehicleCard(vehicle: LastConnectedVehicle, onReconnect: () -> Unit) {
    val endpointSummary = when (vehicle.kind) {
        LastConnectedVehicle.Kind.BLUETOOTH -> "Bluetooth · ${vehicle.addressOrHost}"
        LastConnectedVehicle.Kind.LAN -> "Wi-Fi · ${vehicle.addressOrHost}:${vehicle.port}"
    }
    if (Style.expressive) {
        val line = if (vehicle.connectedAtMs > 0L) "Last connected ${formatLastConnected(vehicle.connectedAtMs)}" else endpointSummary
        return ExpressiveCarCard(vehicle.name, line, CarState.AWAY, "Reconnect", onReconnect)
    }
    CardGroup {
        ListRow(
            title = vehicle.name,
            summary = endpointSummary,
            leadingIcon = AppIcon.CAR.painter(),
            leadingCircleColor = Style.colors.accent,
            showDivider = vehicle.connectedAtMs > 0L
        )
        if (vehicle.connectedAtMs > 0L) {
            ListRow(
                title = "Last connected",
                value = formatLastConnected(vehicle.connectedAtMs),
                showDivider = false
            )
        }
        Box(Modifier.fillMaxWidth().padding(16.dp)) {
            ActionButton("Reconnect", Modifier.fillMaxWidth(), onClick = onReconnect)
        }
    }
}

@Composable
private fun ShizukuBannerCard(
    state: ShizukuState,
    onRequestShizuku: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onRecheckShizuku: () -> Unit
) {
    val (title, summary, buttonLabel, onAction) = when (state) {
        ShizukuState.NotInstalled -> Quad(
            "Shizuku is required",
            "Install and start Shizuku so DriveBeam can run your apps on the car screen.",
            "Get Shizuku",
            onOpenShizukuApp
        )
        ShizukuState.NotRunning -> Quad(
            "Start Shizuku",
            "Shizuku isn't running right now. Start it in the Shizuku app, then return here.",
            "Open Shizuku",
            onOpenShizukuApp
        )
        ShizukuState.NeedsPermission -> Quad(
            "Allow Shizuku access",
            "Grant permanent Shizuku access so your car launcher and apps are always ready.",
            "Allow Shizuku",
            onRequestShizuku
        )
        ShizukuState.Denied -> Quad(
            "Shizuku access denied",
            "Enable DriveBeam in the Shizuku app under Authorized applications.",
            "Open Shizuku",
            onOpenShizukuApp
        )
        ShizukuState.Connecting -> Quad(
            "Connecting to Shizuku",
            "Starting the car display service…",
            null,
            onRecheckShizuku
        )
        is ShizukuState.Ready -> return
    }
    CardGroup {
        ListRow(
            title = title,
            summary = summary,
            leadingIcon = AppIcon.INFO.painter(),
            leadingCircleColor = Style.colors.accent,
            showDivider = false,
            onClick = if (buttonLabel == null) onAction else null
        )
        if (state == ShizukuState.Connecting) {
            Waiting()
        } else if (buttonLabel != null) {
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
                ActionButton(buttonLabel, Modifier.fillMaxWidth(), onClick = onAction)
            }
        }
    }
}

@Composable
private fun ShizukuSettingsCard(
    state: ShizukuState,
    onRequestShizuku: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onRecheckShizuku: () -> Unit
) {
    val (value, summary, onClick) = when (state) {
        is ShizukuState.Ready -> Triple(
            "Connected",
            "Always on · Car launcher, apps, and Bluetooth address ready",
            onRecheckShizuku
        )
        ShizukuState.Connecting -> Triple(
            "Connecting…",
            "Starting the car display service",
            onRecheckShizuku
        )
        ShizukuState.NeedsPermission -> Triple(
            "Permission required",
            "Tap to allow DriveBeam to use Shizuku",
            onRequestShizuku
        )
        ShizukuState.Denied -> Triple(
            "Denied",
            "Tap to open Shizuku and enable DriveBeam",
            onOpenShizukuApp
        )
        ShizukuState.NotRunning -> Triple(
            "Not running",
            "Tap to open Shizuku and start the service",
            onOpenShizukuApp
        )
        ShizukuState.NotInstalled -> Triple(
            "Not installed",
            "Tap to get Shizuku for the full car app launcher",
            onOpenShizukuApp
        )
    }
    CardGroup {
        ListRow(
            title = "Shizuku service",
            value = value,
            summary = summary,
            leadingIcon = AppIcon.INFO.painter(),
            leadingCircleColor = Style.colors.accent,
            showDivider = false,
            onClick = onClick
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun AppDisplayRow(onClick: () -> Unit, showDivider: Boolean) = ListRow(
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
    CardGroup {
        if (avail != null) {
            val newLabel = if (avail.isBeta) "v${avail.versionName} (Beta)" else "v${avail.versionName}"
            ListRow(
                title = "Update available: $newLabel",
                summary = "Installed: $versionBadge · Checks each time you open the app",
                showDivider = avail.notes.isNotBlank()
            )
            if (avail.notes.isNotBlank()) {
                Text(
                    text = avail.notes.take(400),
                    style = Style.type.body,
                    color = Style.colors.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
            val progress = state.downloadProgress
            if (progress != null) {
                ProgressLine({ progress }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp))
            }
            state.error?.let { err ->
                // INFERRED: semantic error tint harmonised with One UI dark/light surfaces.
                Text(err, style = Style.type.caption, color = Style.colors.negative, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            state.statusMessage?.let { msg ->
                if (state.error == null) {
                    Text(msg, style = Style.type.caption, color = Style.colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
            }
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
                val label = when {
                    progress != null -> "Downloading ${(progress * 100).toInt()}%"
                    state.downloadedApkPath != null -> "Install $newLabel"
                    else -> "Download & install $newLabel"
                }
                ActionButton(label, Modifier.fillMaxWidth(), enabled = progress == null, onClick = onDownloadUpdate)
            }
        } else {
            val summary = state.error
                ?: state.statusMessage
                ?: if (state.lastCheckedMs > 0L) {
                    val fmt = SimpleDateFormat("dd MMM, HH:mm", LocalConfiguration.current.locales[0]).format(Date(state.lastCheckedMs))
                    "Checked $fmt · Checks each time you open the app"
                } else {
                    "Checks each time you open the app"
                }
            ListRow(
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
    if (Style.expressive) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ExpressiveCarCard(target.name, describe(stage), if (stage is SessionStage.Streaming) CarState.CONNECTED else CarState.CONNECTING, "Disconnect", onStop)
        CardGroup { SessionDetails(stage, target, showing) }
    } else CardGroup {
        ListRow(target.name, summary = describe(stage), leadingIcon = AppIcon.CAR.painter(), leadingCircleColor = Style.colors.accent)
        if (stage !is SessionStage.Streaming) Waiting()
        SessionDetails(stage, target, showing)
        Box(Modifier.fillMaxWidth().padding(16.dp)) { ActionButton("Disconnect", Modifier.fillMaxWidth(), onClick = onStop) }
    }
}

@Composable
private fun SessionDetails(stage: SessionStage, target: Target, showing: String?) {
    if (stage is SessionStage.Streaming) {
        if (showing != null) ListRow("Showing", value = showing)
        ListRow("Display", value = "${stage.display.widthPixels} × ${stage.display.heightPixels}, up to ${stage.display.maxFps} fps")
        ListRow("Sending", value = "%.0f fps, %d kbps, %d dropped".format(stage.videoFps, stage.videoBitrateKbps, stage.droppedFrames))
    } else if (target is Target.PairNewCar && stage is SessionStage.BluetoothIap2) {
        ListRow(
            "Pair from the car's screen",
            summary = "Open \"Connect new device\" -> Apple CarPlay on the head unit while this phone is discoverable."
        )
    } else if (target is Target.Bluetooth && stage is SessionStage.BluetoothIap2) {
        ListRow("Start wireless CarPlay on the head unit", summary = "It connects to this phone over Bluetooth, then Wi-Fi.")
    }
}

@Composable
private fun BluetoothCard(
    paired: List<PairedDevice>?,
    onGrant: () -> Unit,
    onConnect: (Target) -> Unit,
    onPairNewCar: () -> Unit
) {
    CardGroup {
        when {
            paired == null -> ListRow(
                "Allow nearby devices", summary = "Needed to reach head units over Bluetooth and Wi-Fi.", showDivider = false, onClick = onGrant
            )
            else -> {
                if (paired.isEmpty()) {
                    ListRow("No paired devices", summary = "Use \"Pair a new car\" below or pair in Android's Bluetooth settings.", showDivider = true)
                } else {
                    paired.forEach { device ->
                        ListRow(
                            device.name,
                            value = if (device.isHeadUnit) "CarPlay head unit" else null,
                            leadingIcon = AppIcon.BLUETOOTH.painter(),
                            showDivider = true,
                            onClick = { onConnect(Target.Bluetooth(device.name, device.address)) }
                        )
                    }
                }
                ListRow(
                    "Pair a new car",
                    summary = "Make this phone discoverable as a CarPlay device",
                    leadingIcon = AppIcon.CAR.painter(),
                    leadingCircleColor = Style.colors.accent,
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
    CardGroup {
        receivers.forEach { receiver ->
            ListRow(
                receiver.name, summary = "${receiver.host}:${receiver.port}",
                leadingIcon = AppIcon.WIFI.painter(),
                onClick = { onConnect(Target.Lan(receiver.name, receiver.host, receiver.port)) }
            )
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicTextField(
                value = address,
                onValueChange = onAddress,
                singleLine = true,
                textStyle = Style.type.listPrimary.copy(color = Style.colors.onSurface),
                cursorBrush = SolidColor(Style.colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { typed?.let(onConnect) }),
                modifier = Modifier.weight(1f).semantics { contentDescription = "Head unit address" },
                decorationBox = { field ->
                    Box(
                        Modifier.height(48.dp).clip(CircleShape).background(Style.colors.surfaceContainer).padding(horizontal = 18.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (address.isEmpty()) Text("Address, such as 192.168.1.20", style = Style.type.body, color = Style.colors.onSurfaceVariant, maxLines = 1)
                        field()
                    }
                }
            )
            ActionButton("Connect", enabled = typed != null) { typed?.let(onConnect) }
        }
    }
}

internal fun LastConnectedVehicle.toTarget(): Target = when (kind) {
    LastConnectedVehicle.Kind.BLUETOOTH -> Target.Bluetooth(name, addressOrHost)
    LastConnectedVehicle.Kind.LAN -> Target.Lan(name, addressOrHost, port)
}

private fun vehicleChannelLabel(kind: LastConnectedVehicle.Kind): String = when (kind) {
    LastConnectedVehicle.Kind.BLUETOOTH -> "Bluetooth"
    LastConnectedVehicle.Kind.LAN -> "Wi-Fi"
}

internal fun formatLastConnected(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val then = Calendar.getInstance().apply { timeInMillis = timestampMs }
    val now = Calendar.getInstance().apply { timeInMillis = nowMs }
    val sameDay = then.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
        then.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
    return if (sameDay) {
        "Today, ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestampMs))}"
    } else {
        SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(timestampMs))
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

private const val LOG_EVERY_MS = 250L
private val LOG_TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

private fun formatHeading(entry: ProtocolLogEntry): String {
    val time = LOG_TIME.format(Instant.ofEpochMilli(entry.timestampMs).atZone(ZoneId.systemDefault()))
    val arrow = when (entry.direction) {
        ProtocolLogEntry.Direction.TX -> "sent"
        ProtocolLogEntry.Direction.RX -> "received"
        ProtocolLogEntry.Direction.INTERNAL -> "info"
    }
    return "$time  ${entry.layer}  $arrow"
}

internal fun formatLine(entry: ProtocolLogEntry): String = "${formatHeading(entry)}  ${entry.summary}"
