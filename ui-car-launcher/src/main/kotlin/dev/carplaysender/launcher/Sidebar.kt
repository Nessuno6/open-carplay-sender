package dev.carplaysender.launcher

import dev.carplaysender.dashboard.style.AppIcon
import dev.carplaysender.dashboard.style.MaterialGlyphs
import android.content.Context
import android.os.BatteryManager
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import dev.carplaysender.dashboard.oneui.OneUiDuration
import dev.carplaysender.dashboard.oneui.OneUiEasing
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

/** Bars of a full mobile signal. */
private const val SIGNAL_LEVELS = 4

@Composable
internal fun Sidebar(host: CarLauncherHost, catalog: AppCatalog?) {
    val state by host.state.collectAsStateWithLifecycle()
    val settings by CarPreferences.get(LocalContext.current).settings.collectAsStateWithLifecycle()
    val map = catalog?.mapApp(settings)
    val music = catalog?.find(state.media?.packageName) ?: catalog?.musicApp(settings)
    val phone = catalog?.phoneApp?.takeIf { it.packageName !in settings.hiddenApps }
    val appOpen = state.visibleApps.isNotEmpty()

    BoxWithConstraints(
        Modifier.fillMaxSize().background(CarColors.Page).padding(CarDimens.Margin).clip(CarDimens.Panel).background(CarColors.Sidebar)
    ) {
        // Six targets, or seven in a car, the clock and gaps have to fit; 48dp is the smallest comfortable target.
        val targets = if (state.car != null) 7 else 6
        val icon = minOf(maxWidth * 0.56f, maxHeight * (if (targets == 7) 0.1f else 0.115f)).coerceIn(40.dp, 72.dp)
        // Fixed distances: a target must not move when another one appears.
        val gap = ((maxHeight - 28.dp - 48.dp - icon * targets) / targets).coerceIn(4.dp, 28.dp)
        Column(
            Modifier.fillMaxSize().padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            val call = state.call
            if (call != null) CallPill(call, host::showCall) else Status()
            if (state.assistant != null) AssistantSlot(catalog, state.assistant, icon, host::talkToAssistant)
            for (app in listOfNotNull(map, music, phone).distinct()) {
                AppSlot(app, active = app.packageName in state.visibleApps, icon) { host.open(app.packageName) }
            }
            Spacer(Modifier.weight(1f))
            if (appOpen) {
                GlyphSlot(AppIcon.SPLIT.painter(on = state.split != null), if (state.split != null) "Show one app" else "Show two apps", icon, active = state.split != null) {
                    if (state.split != null) host.endSplit() else host.show(CarPage.PICK_FOR_SPLIT)
                }
            }
            // Home also brings apps back from the phone. Without the taskbar this is the only way to all apps, so it stays; the map's card brings the map back.
            if (!appOpen && state.page == CarPage.HOME && (state.onPhone.isEmpty() || !settings.taskbar)) {
                AppsSlot(icon) { host.show(CarPage.APPS) }
            } else {
                GlyphSlot(AppIcon.HOME.painter(), "Home", icon, onClick = host::home)
            }
            state.car?.let { car ->
                if (car.icon != null) AppSlot(CarApp(car.label, "", "", car.icon), active = false, icon, host::showCar)
                else GlyphSlot(AppIcon.CAR.painter(), car.label, icon, onClick = host::showCar)
            }
        }
    }
}

@Composable
private fun Status() {
    val context = LocalContext.current
    val status by produceState(readStatus(context)) {
        while (true) {
            delay(1000 - System.currentTimeMillis() % 1000)
            value = readStatus(context)
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(status.time, style = Style.type.toolbarTitle, color = Style.colors.onSurface, maxLines = 1)
        Row(
            Modifier.padding(top = 3.dp).semantics { contentDescription = status.description },
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            BatteryGlyph(status.battery, status.charging)
            SignalGlyph(status.signal)
        }
    }
}

@Composable
private fun BatteryGlyph(percent: Int, charging: Boolean) {
    val color = if (charging) CarColors.Charging else Style.colors.onSurface
    if (Style.expressive) return Icon(MaterialGlyphs.battery(percent, charging), null, Modifier.size(20.dp), tint = color)
    Canvas(Modifier.size(19.dp, 10.dp)) {
        val body = Size(size.width - 2.5.dp.toPx(), size.height)
        val line = 1.2.dp.toPx()
        drawRoundRect(color, Offset(line / 2, line / 2), Size(body.width - line, body.height - line), CornerRadius(2.5.dp.toPx()), Stroke(line))
        drawRoundRect(color, Offset(body.width + .6.dp.toPx(), size.height * .3f), Size(1.6.dp.toPx(), size.height * .4f), CornerRadius(1.dp.toPx()))
        val inset = 2.4.dp.toPx()
        drawRoundRect(color, Offset(inset, inset), Size((body.width - inset * 2) * percent.coerceIn(0, 100) / 100f, body.height - inset * 2), CornerRadius(1.dp.toPx()))
    }
}

/** Four bars, all dim without a mobile signal. */
@Composable
private fun SignalGlyph(level: Int?) {
    val color = Style.colors.onSurface
    if (Style.expressive) return Icon(MaterialGlyphs.signal(level ?: 0), null, Modifier.size(16.dp), tint = color)
    Canvas(Modifier.size(14.dp, 10.dp)) {
        val step = size.width / SIGNAL_LEVELS
        repeat(SIGNAL_LEVELS) { i ->
            val height = size.height * (i + 1) / SIGNAL_LEVELS
            val bar = if (i < (level ?: 0)) color else color.copy(alpha = .3f)
            drawRoundRect(bar, Offset(step * i, size.height - height), Size(step * .68f, height), CornerRadius(.8.dp.toPx()))
        }
    }
}

private data class Status(val time: String, val battery: Int, val charging: Boolean, val signal: Int?) {
    val description get() = "Battery $battery%" + (if (charging) ", charging" else "") +
        if (signal == null) ", no mobile signal" else ", mobile signal $signal of $SIGNAL_LEVELS"
}

private fun readStatus(context: Context): Status {
    val battery = context.getSystemService(BatteryManager::class.java)
    return Status(
        time = DateFormat.format(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", System.currentTimeMillis()).toString(),
        battery = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
        charging = battery.isCharging,
        // Some phones refuse or have no mobile network; the bars are not worth a crash.
        signal = runCatching { context.getSystemService(TelephonyManager::class.java)?.signalStrength?.level }.getOrNull()
    )
}

@Composable
private fun AppSlot(app: CarApp, active: Boolean, size: Dp, onClick: () -> Unit) {
    if (Style.expressive) return ExpressiveAppSlot(app, active, size, onClick)
    val scale by animateFloatAsState(if (active) 1.2f else 1f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default), label = "active")
    Box(
        Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }.pressable(RecoilKind.Button, Style.shapes.tile, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Image(app.icon, app.label, Modifier.fillMaxSize()) }
}

/** Google's assistant is Gemini, whose icon belongs to a separate app. */
@Composable
private fun AssistantSlot(catalog: AppCatalog?, assistant: String?, size: Dp, onClick: () -> Unit) {
    val context = LocalContext.current
    val app = if (assistant == "com.google.android.googlequicksearchbox") catalog?.find("com.google.android.apps.bard") ?: catalog?.find(assistant) else catalog?.find(assistant)
    // Bixby, for one, need not have an entry among the phone's apps.
    val ownIcon = remember(assistant, app) {
        if (app != null || assistant == null) null
        else runCatching { context.packageManager.getApplicationIcon(assistant).toBitmap(192, 192).asImageBitmap() }.getOrNull()
    }
    if (app != null) AppSlot(app, active = false, size, onClick)
    else if (ownIcon != null) AppSlot(CarApp("Assistant", assistant.orEmpty(), "", ownIcon), active = false, size, onClick)
    else GlyphSlot(AppIcon.ASSISTANT.painter(), "Assistant", size, onClick = onClick)
}

/** All apps, with the four dots of Samsung's drawer. */
@Composable
private fun AppsSlot(size: Dp, onClick: () -> Unit) {
    if (Style.expressive) return ExpressiveGlyphSlot(AppIcon.APPS.painter(), "All apps", size, active = false, onClick)
    Box(
        Modifier.size(size).clip(Style.shapes.tile).background(CarColors.Tile).semantics { contentDescription = "All apps" }
            .pressable(RecoilKind.Button, Style.shapes.tile, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val dots = DRAWER_DOTS + CarColors.LastDrawerDot
        Canvas(Modifier.fillMaxSize(0.5f)) {
            val dot = this.size.width * .2f
            for ((i, color) in dots.withIndex()) {
                drawCircle(color, dot, Offset(this.size.width * (.24f + .52f * (i % 2)), this.size.height * (.24f + .52f * (i / 2))))
            }
        }
    }
}

private val DRAWER_DOTS = listOf(Color(0xFF4D9BFF), Color(0xFF5BD67A), Color(0xFF9B7BFF))

@Composable
private fun GlyphSlot(icon: Painter, label: String, size: Dp, active: Boolean = false, onClick: () -> Unit) {
    if (Style.expressive) return ExpressiveGlyphSlot(icon, label, size, active, onClick)
    Box(
        Modifier.size(size).clip(Style.shapes.tile).background(if (active) Style.colors.accent else CarColors.Tile)
            .pressable(RecoilKind.Button, Style.shapes.tile, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = if (active) Style.onAccent else Style.colors.onSurface, modifier = Modifier.fillMaxSize(0.56f)) }
}
