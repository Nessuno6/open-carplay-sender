package dev.carplaysender.launcher

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    if (state.homeMapEmbedded) {
        // The live map app owns the left 57% window; this window shows the right-side widgets
        // without overlapping the map, so tapping music or shortcuts never covers the map.
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            BriefCard(Modifier.weight(0.9f).fillMaxWidth())
            if (mapApp != null) {
                Row(
                    Modifier.fillMaxWidth().clip(OneUiShapes.Card).background(CarColors.Card).padding(4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Shortcut(R.drawable.oui_fallback_home, "Home", Modifier.weight(1f)) { host.navigateTo(Place.HOME) }
                    Shortcut(R.drawable.oui_fallback_work, "Work", Modifier.weight(1f)) { host.navigateTo(Place.WORK) }
                }
            }
            MusicCard(host, state, catalog?.musicApp(settings), Modifier.weight(2.0f).fillMaxWidth())
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(20.dp)) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                MapCard(host, mapApp, loading = catalog == null, Modifier.weight(1.55f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    BriefCard(Modifier.weight(1f).fillMaxWidth())
                    MusicCard(host, state, catalog?.musicApp(settings), Modifier.weight(2.1f).fillMaxWidth())
                }
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                MapCard(host, mapApp, loading = catalog == null, Modifier.weight(1.4f).fillMaxWidth())
                BriefCard(Modifier.weight(.6f).fillMaxWidth())
                MusicCard(host, state, catalog?.musicApp(settings), Modifier.weight(1.2f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun MapCard(host: CarLauncherHost, app: CarApp?, loading: Boolean, modifier: Modifier) {
    Box(
        modifier.clip(OneUiShapes.Panel).background(CarColors.MapCard)
            .recoilClickable(RecoilKind.Card, OneUiShapes.Panel, enabled = app != null) { app?.let { host.open(it.packageName) } }
            .padding(20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (app != null) Image(app.icon, null, Modifier.size(52.dp))
            Text(app?.label ?: if (loading) "" else "No map app installed", style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface)
        }
        if (app != null) {
            Row(
                Modifier.align(Alignment.BottomStart).clip(OneUiShapes.Card).background(CarColors.Shortcuts).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Shortcut(R.drawable.oui_fallback_home, "Home") { host.navigateTo(Place.HOME) }
                Shortcut(R.drawable.oui_fallback_work, "Work") { host.navigateTo(Place.WORK) }
            }
        }
    }
}

@Composable
private fun Shortcut(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 52.dp).recoilClickable(RecoilKind.Button, OneUiShapes.Card, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
    ) {
        Icon(painterResource(icon), null, tint = OneUi.colors.onSurface, modifier = Modifier.size(24.dp))
        Text(label, style = OneUi.type.listPrimary, color = OneUi.colors.onSurface, modifier = Modifier.padding(start = 8.dp), maxLines = 1)
    }
}

@Composable
private fun BriefCard(modifier: Modifier) {
    val context = LocalContext.current
    val brief by produceState(Brief(greeting(), "", null)) {
        while (true) {
            value = Brief(greeting(), DateFormat.getDateInstance(DateFormat.FULL).format(Date()), nextEvent(context))
            delay(60_000)
        }
    }
    Column(modifier.clip(OneUiShapes.Panel).background(CarColors.Card).padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.Center) {
        Text(brief.greeting, style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, maxLines = 1)
        Text(brief.event ?: brief.date, style = OneUi.type.body, color = OneUi.colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private data class Brief(val greeting: String, val date: String, val event: String?)

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

@Composable
private fun MusicCard(host: CarLauncherHost, state: CarUiState, fallback: CarApp?, modifier: Modifier) {
    val now = rememberNowPlaying(state.media)
    val packageName = if (now != null) state.media?.packageName else fallback?.packageName
    Box(
        modifier.clip(OneUiShapes.Panel).background(CarColors.Card)
            .recoilClickable(RecoilKind.Card, OneUiShapes.Panel, enabled = packageName != null) { packageName?.let(host::open) }
    ) {
        now?.art?.let {
            Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(CarColors.ArtScrim))
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.Bottom) {
            Text(now?.title ?: fallback?.label ?: "Music", style = OneUi.type.toolbarTitle, color = OneUi.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(now?.artist ?: "Nothing playing", style = OneUi.type.body, color = OneUiGray.G20, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                val controls = state.media?.transportControls
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Control(R.drawable.oui_fallback_skip_previous, "Previous") { controls?.skipToPrevious() }
                    if (now.playing) Control(R.drawable.oui_fallback_pause, "Pause") { controls?.pause() }
                    else Control(R.drawable.oui_fallback_play, "Play") { controls?.play() }
                    Control(R.drawable.oui_fallback_skip_next, "Next") { controls?.skipToNext() }
                }
            }
        }
    }
}

@Composable
private fun Control(icon: Int, label: String, onClick: () -> Unit) {
    Box(Modifier.size(56.dp).recoilClickable(RecoilKind.Button, CircleShape, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), label, tint = OneUi.colors.onSurface, modifier = Modifier.size(36.dp))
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
                    Box(Modifier.size(size).clip(OneUiShapes.TileSmall).background(OneUiGray.G95), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.oui_tw_ic_ab_setting_mtrl), null, tint = OneUi.colors.onSurface, modifier = Modifier.size(size * 0.6f))
                    }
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
