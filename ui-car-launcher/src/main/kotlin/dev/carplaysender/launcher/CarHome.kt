package dev.carplaysender.launcher

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.LocalOneUiColors
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiDarkColors
import dev.carplaysender.dashboard.oneui.OneUiDuration
import dev.carplaysender.dashboard.oneui.OneUiEasing
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.time.LocalTime
import java.util.Date

@Composable
internal fun CarHome(host: CarLauncherHost, catalog: AppCatalog?) {
    val state by host.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(CarColors.Page)) {
        AnimatedContent(
            state.page,
            transitionSpec = {
                fadeIn(tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default)) togetherWith fadeOut(tween(OneUiDuration.RecoilPress))
            },
            label = "page"
        ) { page ->
            when (page) {
                CarPage.HOME -> Cards(host, state, catalog)
                CarPage.APPS -> AppGrid(catalog, title = null, host = host) { host.open(it.packageName) }
                CarPage.PICK_FOR_SPLIT -> AppGrid(catalog, title = "Choose an app for the other half", host = host, likely = state.recentApps) { host.openBeside(it.packageName) }
                CarPage.SETTINGS -> CarSettingsPage(host, catalog)
                CarPage.ON_PHONE -> OnPhonePage(host, state, catalog)
            }
        }
    }
}

/** The page header of Samsung Auto: a back arrow and a title. */
@Composable
internal fun PageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).recoilClickable(RecoilKind.Button, CircleShape, onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.oui_fallback_chevron_left), "Back", tint = OneUi.colors.onSurface, modifier = Modifier.size(28.dp))
        }
        Text(title, style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun Cards(host: CarLauncherHost, state: CarUiState, catalog: AppCatalog?) {
    val settings by CarPreferences.get(LocalContext.current).settings.collectAsStateWithLifecycle()
    val mapApp = catalog?.mapApp(settings)
    val musicApp = catalog?.musicApp(settings)
    val gap = CarDimens.Margin
    if (state.homeMapEmbedded) {
        // The map's card lies left of this window; see CarLayout.homeMapSplit.
        Column(Modifier.fillMaxSize().padding(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            BriefCard(Modifier.weight(1f).fillMaxWidth())
            if (!state.homeMapFramed && mapApp != null) PlaceShortcuts(host)
            MusicCard(host, state, musicApp, Modifier.weight(2.15f).fillMaxWidth())
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = gap, end = gap, bottom = gap)) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                MapCard(host, mapApp, loading = catalog == null, mapApp?.packageName in state.onPhone, Modifier.weight(.61f).fillMaxHeight())
                Column(Modifier.weight(.39f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    BriefCard(Modifier.weight(1f).fillMaxWidth())
                    MusicCard(host, state, musicApp, Modifier.weight(2.15f).fillMaxWidth())
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                MapCard(host, mapApp, loading = catalog == null, mapApp?.packageName in state.onPhone, Modifier.weight(1.4f).fillMaxWidth())
                BriefCard(Modifier.weight(.5f).fillMaxWidth())
                MusicCard(host, state, musicApp, Modifier.weight(1.2f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun MapCard(host: CarLauncherHost, app: CarApp?, loading: Boolean, onPhone: Boolean, modifier: Modifier) {
    Box(
        modifier.clip(CarDimens.Panel).background(CarColors.MapCard)
            .recoilClickable(RecoilKind.Card, CarDimens.Panel, enabled = app != null) { if (onPhone) host.home() else app?.let { host.open(it.packageName) } }
            .padding(8.dp)
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (app != null) Image(app.icon, null, Modifier.size(44.dp))
            Text(app?.label ?: if (loading) "" else "No map app installed", style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface)
        }
        if (app != null && onPhone) {
            Column(Modifier.align(Alignment.Center).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Open on your phone", style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, textAlign = TextAlign.Center)
                Text("Tap here or press Home to bring it back", style = OneUi.type.body, color = OneUi.colors.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
        if (app != null) PlaceShortcuts(host, Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun BriefCard(modifier: Modifier) {
    val context = LocalContext.current
    val brief by produceState(Brief(greeting(), today(), null)) {
        while (true) {
            value = Brief(greeting(), today(), nextEvent(context))
            delay(60_000)
        }
    }
    Column(
        modifier.clip(CarDimens.Panel).background(CarColors.Card).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Text(brief.greeting, style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, maxLines = 1)
        Text(brief.event ?: brief.date, style = OneUi.type.body, color = OneUi.colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private data class Brief(val greeting: String, val date: String, val event: String?)

private fun today(): String = DateFormat.getDateInstance(DateFormat.FULL).format(Date())

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

/** @param onScreen whether anybody can see the card; its waves stand still otherwise */
@Composable
internal fun MusicCard(host: CarLauncherHost, state: CarUiState, fallback: CarApp?, modifier: Modifier, onScreen: Boolean = state.visibleApps.isEmpty()) {
    val now = rememberNowPlaying(state.media)
    val app = if (now != null) AppCatalog.current.collectAsStateWithLifecycle().value?.find(state.media?.packageName) else fallback
    val packageName = if (now != null) state.media?.packageName else fallback?.packageName
    Box(
        modifier.clip(CarDimens.Panel).background(CarColors.Card)
            .recoilClickable(RecoilKind.Card, CarDimens.Panel, enabled = packageName != null) { packageName?.let(host::open) }
    ) {
        if (now?.art != null) {
            Image(now.art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(CarColors.ArtScrim))
        } else {
            Disc(Modifier.fillMaxSize())
        }
        if (app != null) Image(app.icon, app.label, Modifier.align(Alignment.TopEnd).padding(12.dp).size(36.dp))
        // On a cover the text is white in the light look too.
        CompositionLocalProvider(LocalOneUiColors provides if (now?.art != null) OneUiDarkColors else OneUi.colors) { Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom
        ) {
            val title = now?.title ?: if (fallback != null) "Nothing playing" else "No music app installed"
            Text(title, style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!now?.artist.isNullOrEmpty()) {
                Text(now!!.artist, style = OneUi.type.body, color = OneUi.colors.onSurface.copy(alpha = .8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            now?.progress?.let { MediaProgress(it, now.art, moving = now.playing && onScreen) }
            val controls = state.media?.transportControls.takeIf { now != null }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Control(R.drawable.oui_fallback_skip_previous, "Previous", controls != null) { controls?.skipToPrevious() }
                if (now?.playing == true) Control(R.drawable.oui_fallback_pause, "Pause", controls != null) { controls?.pause() }
                else Control(R.drawable.oui_fallback_play, "Play", controls != null) { controls?.play() }
                Control(R.drawable.oui_fallback_skip_next, "Next", controls != null) { controls?.skipToNext() }
            }
        } }
    }
}

/** The record Samsung Auto shows while there is no cover. */
@Composable
private fun Disc(modifier: Modifier) {
    val colors = CarColors
    Canvas(modifier) {
        val middle = Offset(size.width / 2, size.height * .46f)
        val radius = minOf(size.width, size.height) * .36f
        drawCircle(colors.DiscRing, radius * 1.16f, middle, style = Stroke(1.5.dp.toPx()))
        drawCircle(colors.Disc, radius, middle)
        drawCircle(colors.Card, radius * .32f, middle)
        drawCircle(colors.Disc, radius * .2f, middle)
    }
}

@Composable
private fun Control(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).recoilClickable(RecoilKind.Button, CircleShape, enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, tint = OneUi.colors.onSurface.copy(alpha = if (enabled) 1f else .45f), modifier = Modifier.size(34.dp))
    }
}

@Composable
private fun AppGrid(catalog: AppCatalog?, title: String?, host: CarLauncherHost, likely: List<String>? = null, onPick: (CarApp) -> Unit) {
    val settings by CarPreferences.get(LocalContext.current).settings.collectAsStateWithLifecycle()
    val shown = remember(catalog, settings, likely) {
        val all = catalog?.apps.orEmpty().filter { it.packageName !in settings.hiddenApps }
        // Next to an open app people want music, a map or what they just used, not the alphabet.
        val first = if (likely == null || catalog == null) emptyList()
        else (listOfNotNull(catalog.musicApp(settings), catalog.mapApp(settings)) + likely.mapNotNull(catalog::find)).distinct()
        val open = likely?.firstOrNull()
        (first + (all - first.toSet())).filter { it.packageName != open }
    }
    Column(Modifier.fillMaxSize()) {
        if (title != null) PageHeader(title) { host.show(CarPage.HOME) }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(124.dp),
            contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (title == null) item(key = "settings") {
                GridEntry("Car settings", onClick = { host.show(CarPage.SETTINGS) }) { size ->
                    Box(Modifier.size(size).clip(OneUiShapes.TileSmall).background(CarColors.Tile), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.oui_tw_ic_ab_setting_mtrl), null, tint = OneUi.colors.onSurface, modifier = Modifier.size(size * 0.6f))
                    }
                }
            }
            // Also here, because the knob cannot reach the taskbar.
            if (title == null) items(settings.combos.distinct(), key = { it.encode() }) { combo ->
                val apps = combo.apps(catalog, settings)?.all?.mapNotNull { catalog?.find(it) } ?: return@items
                GridEntry(apps.joinToString(" + ") { it.label }, onClick = { host.openCombo(combo) }) { size ->
                    Box(Modifier.size(size).clip(OneUiShapes.TileSmall).background(CarColors.Tile), contentAlignment = Alignment.Center) { ComboIcon(apps, size * .46f) }
                }
            }
            items(shown, key = { it.packageName }) { app ->
                GridEntry(app.label, onClick = { onPick(app) }) { size -> Image(app.icon, null, Modifier.size(size)) }
            }
        }
    }
}

@Composable
private fun GridEntry(label: String, onClick: () -> Unit, icon: @Composable (Dp) -> Unit) {
    Column(
        Modifier.recoilClickable(RecoilKind.Button, OneUiShapes.TileSmall, onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        icon(72.dp)
        Text(label, style = OneUi.type.body, color = OneUi.colors.onSurface, textAlign = TextAlign.Center, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    }
}
