package dev.carplaysender.launcher

import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.scaleIn
import dev.carplaysender.dashboard.style.AppIcon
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.time.LocalTime
import java.util.Date
import dev.carplaysender.dashboard.oneui.LocalOneUiColors
import dev.carplaysender.dashboard.oneui.OneUiDarkColors
import dev.carplaysender.dashboard.oneui.OneUiDuration
import dev.carplaysender.dashboard.oneui.OneUiEasing
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

@Composable
internal fun CarHome(host: CarLauncherHost, catalog: AppCatalog?) {
    val state by host.state.collectAsStateWithLifecycle()
    val expressive = Style.expressive
    val grow = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    Box(Modifier.fillMaxSize().background(CarColors.Page)) {
        AnimatedContent(
            state.page,
            transitionSpec = {
                val fade = fadeIn(tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default))
                (if (expressive) fade + scaleIn(grow, initialScale = .94f) else fade) togetherWith fadeOut(tween(OneUiDuration.RecoilPress))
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
        Box(Modifier.size(48.dp).pressable(RecoilKind.Button, CircleShape, onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(AppIcon.BACK.painter(), "Back", tint = Style.colors.onSurface, modifier = Modifier.size(28.dp))
        }
        Text(title, style = Style.type.toolbarTitle, color = Style.colors.onSurface, modifier = Modifier.padding(start = 8.dp))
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
            if (settings.greetingCard) BriefCard(Modifier.weight(1f).fillMaxWidth())
            MusicCard(host, state, musicApp, Modifier.weight(if (settings.greetingCard) 2.15f else 1f).fillMaxWidth())
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(top = gap, end = gap, bottom = gap)) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                MapCard(host, mapApp, loading = catalog == null, mapApp?.packageName in state.onPhone, Modifier.weight(.61f).fillMaxHeight())
                Column(Modifier.weight(.39f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (settings.greetingCard) BriefCard(Modifier.weight(1f).fillMaxWidth())
                    MusicCard(host, state, musicApp, Modifier.weight(if (settings.greetingCard) 2.15f else 1f).fillMaxWidth())
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                MapCard(host, mapApp, loading = catalog == null, mapApp?.packageName in state.onPhone, Modifier.weight(1.4f).fillMaxWidth())
                if (settings.greetingCard) BriefCard(Modifier.weight(.5f).fillMaxWidth())
                MusicCard(host, state, musicApp, Modifier.weight(1.2f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun MapCard(host: CarLauncherHost, app: CarApp?, loading: Boolean, onPhone: Boolean, modifier: Modifier) {
    Box(
        modifier.clip(CarDimens.Panel).background(CarColors.MapCard)
            .pressable(RecoilKind.Card, CarDimens.Panel, enabled = app != null) { if (onPhone) host.home() else app?.let { host.open(it.packageName) } }
            .padding(8.dp)
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (app != null) Image(app.icon, null, Modifier.size(44.dp))
            Text(app?.label ?: if (loading) "" else "No map app installed", style = Style.type.toolbarTitle, color = Style.colors.onSurface)
        }
        if (app != null && onPhone) {
            Column(Modifier.align(Alignment.Center).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Open on your phone", style = Style.type.toolbarTitle, color = Style.colors.onSurface, textAlign = TextAlign.Center)
                Text("Tap here or press Home to bring it back", style = Style.type.body, color = Style.colors.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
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
    val settings by CarPreferences.get(context).settings.collectAsStateWithLifecycle()
    val weather by produceState<Weather?>(null, settings.weather) {
        value = null
        while (settings.weather) {
            value = WeatherSource.now(context)
            delay(if (value == null) 60_000 else 5 * 60_000)
        }
    }
    weather?.let { return WeatherCard(it, brief.greeting, brief.event ?: brief.date, modifier) }
    if (Style.expressive) return ExpressiveBriefCard(brief.greeting, brief.event ?: brief.date, modifier)
    Column(
        modifier.clip(CarDimens.Panel).background(CarColors.Card).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Text(brief.greeting, style = Style.type.toolbarTitle, color = Style.colors.onSurface, maxLines = 1)
        Text(brief.event ?: brief.date, style = Style.type.body, color = Style.colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
    if (Style.expressive) {
        val controls = state.media?.transportControls.takeIf { now != null }
        return ExpressiveMusicCard(
            now, app, modifier, moving = now?.playing == true && onScreen, onOpen = packageName?.let { { host.open(it) } },
            onPrevious = { controls?.skipToPrevious() }, onPlayPause = { if (now?.playing == true) controls?.pause() else controls?.play() }, onNext = { controls?.skipToNext() }
        )
    }
    Box(
        modifier.clip(CarDimens.Panel).background(CarColors.Card)
            .pressable(RecoilKind.Card, CarDimens.Panel, enabled = packageName != null) { packageName?.let(host::open) }
    ) {
        if (now?.art != null) {
            Image(now.art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(CarColors.ArtScrim))
        } else {
            Disc(Modifier.fillMaxSize())
        }
        if (app != null) Image(app.icon, app.label, Modifier.align(Alignment.TopEnd).padding(12.dp).size(36.dp))
        // On a cover the text is white in the light look too.
        CompositionLocalProvider(LocalOneUiColors provides if (now?.art != null) OneUiDarkColors else Style.colors) { Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom
        ) {
            val title = now?.title ?: if (fallback != null) "Nothing playing" else "No music app installed"
            Text(title, style = Style.type.toolbarTitle, color = Style.colors.onSurface, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!now?.artist.isNullOrEmpty()) {
                Text(now!!.artist, style = Style.type.body, color = Style.colors.onSurface.copy(alpha = .8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            now?.progress?.let { MediaProgress(it, now.art, moving = now.playing && onScreen) }
            val controls = state.media?.transportControls.takeIf { now != null }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Control(AppIcon.PREVIOUS, "Previous", controls != null) { controls?.skipToPrevious() }
                if (now?.playing == true) Control(AppIcon.PAUSE, "Pause", controls != null) { controls?.pause() }
                else Control(AppIcon.PLAY, "Play", controls != null) { controls?.play() }
                Control(AppIcon.NEXT, "Next", controls != null) { controls?.skipToNext() }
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
private fun Control(icon: AppIcon, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).pressable(RecoilKind.Button, CircleShape, enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon.painter(), label, tint = Style.colors.onSurface.copy(alpha = if (enabled) 1f else .45f), modifier = Modifier.size(34.dp))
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
                    Box(Modifier.size(size).clip(Style.shapes.tile).background(CarColors.Tile), contentAlignment = Alignment.Center) {
                        Icon(AppIcon.SETTINGS.painter(), null, tint = Style.colors.onSurface, modifier = Modifier.size(size * 0.6f))
                    }
                }
            }
            // Also here, because the knob cannot reach the taskbar.
            if (title == null) items(settings.combos.distinct(), key = { it.encode() }) { combo ->
                val apps = combo.apps(catalog, settings)?.all?.mapNotNull { catalog?.find(it) } ?: return@items
                GridEntry(apps.joinToString(" + ") { it.label }, onClick = { host.openCombo(combo) }) { size ->
                    Box(Modifier.size(size).clip(Style.shapes.tile).background(CarColors.Tile), contentAlignment = Alignment.Center) { ComboIcon(apps, size * .46f) }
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
        Modifier.pressable(RecoilKind.Button, Style.shapes.tile, onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        icon(72.dp)
        Text(label, style = Style.type.body, color = Style.colors.onSurface, textAlign = TextAlign.Center, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    }
}
