package dev.carplaysender.launcher

import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiDuration
import dev.carplaysender.dashboard.oneui.OneUiEasing
import dev.carplaysender.dashboard.oneui.OneUiGray
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
internal fun Sidebar(host: CarLauncherHost, catalog: AppCatalog?) {
    val state by host.state.collectAsStateWithLifecycle()
    val settings by CarPreferences.get(LocalContext.current).settings.collectAsStateWithLifecycle()
    val map = catalog?.mapApp(settings)
    val music = catalog?.find(state.media?.packageName) ?: catalog?.musicApp(settings)
    val recent = state.recentApps.mapNotNull { catalog?.find(it) }.firstOrNull { it != map && it != music }
    val appOpen = state.visibleApps.isNotEmpty()

    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(CarColors.SidebarTop, CarColors.SidebarBottom)))) {
        // Six targets, the clock and gaps have to fit; 48dp is the smallest comfortable target.
        val icon = minOf(maxWidth * 0.46f, maxHeight * 0.105f).coerceIn(40.dp, 72.dp)
        // Fixed distances: a target must not move when another one appears.
        val gap = ((maxHeight - 28.dp - 48.dp - icon * 6) / 6).coerceIn(4.dp, 28.dp)
        Column(
            Modifier.fillMaxSize().padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Status()
            if (state.assistant != null) AssistantSlot(catalog, state.assistant, icon, host::talkToAssistant)
            for (app in listOfNotNull(map, music, recent)) {
                AppSlot(app, active = app.packageName in state.visibleApps, icon) { host.open(app.packageName) }
            }
            Spacer(Modifier.weight(1f))
            if (appOpen) {
                GlyphSlot(painterResource(R.drawable.oui_ic_split_view), if (state.split != null) "Show one app" else "Show two apps", icon, active = state.split != null) {
                    if (state.split != null) host.endSplit() else host.show(CarPage.PICK_FOR_SPLIT)
                }
            }
            if (!appOpen && state.page == CarPage.HOME) {
                GlyphSlot(painterResource(R.drawable.oui_fallback_apps), "All apps", icon) { host.show(CarPage.APPS) }
            } else {
                GlyphSlot(painterResource(R.drawable.oui_fallback_home), "Home", icon) { host.show(CarPage.HOME) }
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
        Text(status.time, style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, maxLines = 1)
        Text(
            "${status.battery}%" + if (status.online) "" else " · Offline",
            style = OneUi.type.caption, color = if (status.charging) CarColors.Charging else OneUi.colors.onSurfaceVariant, maxLines = 1
        )
    }
}

private data class Status(val time: String, val battery: Int, val charging: Boolean, val online: Boolean)

private fun readStatus(context: Context): Status {
    val battery = context.getSystemService(BatteryManager::class.java)
    return Status(
        time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()),
        battery = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
        charging = battery.isCharging,
        online = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
    )
}

@Composable
private fun AppSlot(app: CarApp, active: Boolean, size: Dp, onClick: () -> Unit) {
    val scale by animateFloatAsState(if (active) 1.2f else 1f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default), label = "active")
    Box(
        Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }.recoilClickable(RecoilKind.Button, OneUiShapes.TileSmall, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Image(app.icon, app.label, Modifier.fillMaxSize()) }
}

/** Google's assistant is Gemini, whose icon belongs to a separate app. */
@Composable
private fun AssistantSlot(catalog: AppCatalog?, assistant: String?, size: Dp, onClick: () -> Unit) {
    val app = if (assistant == "com.google.android.googlequicksearchbox") catalog?.find("com.google.android.apps.bard") ?: catalog?.find(assistant) else catalog?.find(assistant)
    if (app != null) AppSlot(app, active = false, size, onClick)
    else GlyphSlot(painterResource(R.drawable.oui_tw_ic_ai_assistant), "Assistant", size, onClick = onClick)
}

@Composable
private fun GlyphSlot(icon: Painter, label: String, size: Dp, active: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(OneUiShapes.TileSmall).background(if (active) OneUi.colors.accent else OneUiGray.G95)
            .recoilClickable(RecoilKind.Button, OneUiShapes.TileSmall, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = OneUi.colors.onSurface, modifier = Modifier.fillMaxSize(0.56f)) }
}
