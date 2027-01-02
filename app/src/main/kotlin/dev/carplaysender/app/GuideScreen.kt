package dev.carplaysender.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.OneUiBottomEdgeVeil
import dev.carplaysender.dashboard.oneui.OneUiDimens
import dev.carplaysender.dashboard.oneui.OneUiTopEdgeVeil
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.ActionButton
import dev.carplaysender.dashboard.style.AppIcon
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.ListRow
import dev.carplaysender.dashboard.style.SectionLabel
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable
import dev.carplaysender.shizuku.ShizukuState
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/** What to do before the first drive. Opens by itself the first time, and from the settings after that. */
@Composable
fun GuideScreen(
    shizukuState: ShizukuState,
    nearbyAllowed: Boolean,
    onRequestShizuku: () -> Unit,
    onOpenShizukuApp: () -> Unit,
    onGrant: () -> Unit,
    onBluetoothSettings: () -> Unit,
    onClose: () -> Unit
) {
    BackHandler(onBack = onClose)
    val haze = remember { HazeState() }
    val scroll = rememberScrollState()

    val firstTime: @Composable () -> Unit = {
        SectionLabel("The first time, while parked")
        CardGroup {
            GuideStep(
                1, "Start Shizuku",
                "This free app lets DriveBeam show your apps on the car's screen. Install it, start it, then allow DriveBeam.",
                done = shizukuState is ShizukuState.Ready,
                button = when (shizukuState) {
                    ShizukuState.NotInstalled -> "Get Shizuku"
                    ShizukuState.NeedsPermission -> "Allow Shizuku"
                    ShizukuState.NotRunning, ShizukuState.Denied -> "Open Shizuku"
                    ShizukuState.Connecting, is ShizukuState.Ready -> null
                },
                onButton = if (shizukuState == ShizukuState.NeedsPermission) onRequestShizuku else onOpenShizukuApp
            )
            GuideStep(
                2, "Allow nearby devices", "The app needs this to reach your car over Bluetooth and Wi-Fi.",
                done = nearbyAllowed, button = "Allow", onButton = onGrant
            )
            GuideStep(
                3, "Connect the phone and the car over normal Bluetooth",
                "The first setup only works if they are already connected, as for calls and music. Add a new device in the car's " +
                    "Bluetooth menu, then choose the car in the phone's Bluetooth settings and wait until it says connected.",
                button = "Open Bluetooth settings", onButton = onBluetoothSettings
            )
            GuideStep(
                4, "Choose your car here",
                "Turn on Wi-Fi, open Cars and tap your car's name. If the car asks whether to use CarPlay, accept."
            )
            GuideStep(
                5, "Join the car's Wi-Fi", "Android may ask to connect to the car's network. Allow it, and CarPlay starts on the car's screen.",
                last = true
            )
        }
    }
    val afterwards: @Composable () -> Unit = {
        SectionLabel("After that")
        CardGroup {
            ListRow(
                "It starts by itself", leadingIcon = AppIcon.CAR.painter(), showDivider = false,
                summary = "When the phone connects to your car over Bluetooth, CarPlay starts too. Shizuku has to be running; " +
                    "without root, start it again after the phone restarts."
            )
        }
        SectionLabel("If it does not work")
        CardGroup {
            ListRow("Check that the car has wireless CarPlay", summary = "CarPlay that only works with a USB cable is not supported.")
            ListRow("Your car is not in the list", summary = "In Cars, tap Pair a new car, then add this phone from the car's CarPlay menu.")
            ListRow(
                "It keeps connecting, or the car hangs up",
                summary = "Pair again from the start. Remove the car in the phone's Bluetooth settings, and remove the phone in the car. " +
                    "Turn on Wait for car to connect in Settings. In Cars, tap Pair a new car. Then add a new phone from the car's " +
                    "CarPlay or phone menu, choose CarPlay if it asks, and wait about two minutes."
            )
            ListRow("Still stuck?", summary = "Settings, Diagnostics, Report a problem sends a log that helps to find the cause.", showDivider = false)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Style.colors.background)) {
        val margin = if (Style.expressive) 16.dp else OneUiDimens.PageMargin
        Column(
            Modifier.fillMaxSize().hazeSource(haze).verticalScroll(scroll)
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = margin).padding(bottom = BUTTON_SPACE)
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = OneUiDimens.ToolbarHeight), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).pressable(RecoilKind.Button, CircleShape, onClick = onClose), contentAlignment = Alignment.Center) {
                    Icon(AppIcon.BACK.painter(), "Back", tint = Style.colors.onSurface, modifier = Modifier.size(OneUiDimens.IconSize))
                }
                Text("How to use", Modifier.padding(start = 4.dp).semantics { heading() }, style = Style.type.subpageTitle, color = Style.colors.onSurface)
            }
            if (this@BoxWithConstraints.maxWidth >= 840.dp) Row(horizontalArrangement = Arrangement.spacedBy(margin)) {
                Column(Modifier.weight(1f)) { firstTime() }
                Column(Modifier.weight(1f)) { afterwards() }
            } else {
                firstTime()
                afterwards()
            }
        }
        // Not over the title, which is at the top until something scrolls.
        OneUiTopEdgeVeil(haze, Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = (scroll.value / OneUiDimens.ToolbarHeight.toPx()).coerceIn(0f, 1f) })
        OneUiBottomEdgeVeil(haze, Modifier.align(Alignment.BottomCenter))
        ActionButton(
            "Got it",
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .navigationBarsPadding().padding(horizontal = 24.dp, vertical = OneUiDimens.BottomNavOffset)
                .widthIn(max = OneUiDimens.BottomNavMaxWidth).fillMaxWidth(),
            onClick = onClose
        )
    }
}

@Composable
private fun GuideStep(
    number: Int, title: String, text: String, done: Boolean = false, button: String? = null, last: Boolean = false, onButton: () -> Unit = {}
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Box(Modifier.size(28.dp).background(Style.colors.accent, CircleShape), contentAlignment = Alignment.Center) {
                Text("$number", style = Style.type.button.copy(fontWeight = FontWeight.Bold), color = Style.onAccent)
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = Style.type.listPrimary, color = Style.colors.onSurface)
                if (done) Text("Done", style = Style.type.listSecondary, color = Style.colors.accent)
                Text(text, style = Style.type.listSecondary, color = Style.colors.onSurfaceVariant)
                if (button != null && !done) {
                    Spacer(Modifier.height(12.dp))
                    ActionButton(button, main = false, onClick = onButton)
                }
            }
        }
        // In Material every step is a cell of its own.
        if (!last && !Style.expressive) Box(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp).height(.5.dp).background(Style.colors.divider))
    }
}

private val BUTTON_SPACE = 88.dp
