package dev.carplaysender.launcher

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.State
import androidx.compose.animation.core.animateFloatAsState
import dev.carplaysender.dashboard.style.AppIcon
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.pressable
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.sin

/*
 * The parts of the car screen that are built differently in Material 3 Expressive. Everything else
 * only takes its colours, type and shapes from the style.
 */

/** Surfaces step up from the page to what floats over it, in the colours of the wallpaper. */
internal fun expressivePalette(scheme: ColorScheme) = CarPalette(
    Page = scheme.surfaceContainer, Sidebar = SolidColor(scheme.surfaceContainerHighest), Charging = scheme.tertiary,
    Card = scheme.surfaceBright, MapCard = scheme.surfaceContainerHighest, Shortcuts = scheme.primaryContainer,
    Tile = scheme.secondaryContainer, LastDrawerDot = scheme.onSecondaryContainer,
    Disc = scheme.secondary, DiscRing = scheme.outlineVariant, Rim = Color.Transparent
)

/** An app in the sidebar. The open one lies on a pill, like a navigation rail's indicator, which grows out of its middle. */
@Composable
internal fun ExpressiveAppSlot(app: CarApp, active: Boolean, size: Dp, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shown = animateFloatAsState(if (active) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "active")
    Box(
        Modifier.size(size * 1.45f, size).drawBehind {
            val part = shown.value
            if (part <= .01f) return@drawBehind
            val width = this.size.width * (.5f + .5f * part)
            drawRoundRect(
                scheme.primary, Offset((this.size.width - width) / 2, 0f), Size(width, this.size.height), CornerRadius(this.size.height / 2), alpha = part.coerceAtMost(1f)
            )
        }.pressable(RecoilKind.Button, RoundedCornerShape(50), onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Image(app.icon, app.label, Modifier.size(size * .78f)) }
}

/** One of the sidebar's own buttons; its corners tell whether it is on. */
@Composable
internal fun ExpressiveGlyphSlot(icon: Painter, label: String, size: Dp, active: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val corner = animateDpAsState(if (active) size / 2 else size * .3f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "corner")
    val color = animateColorAsState(if (active) scheme.primary else scheme.primaryContainer, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "on")
    Box(
        Modifier.size(size * 1.2f, size).roundBackground(corner, color).pressable(RecoilKind.Button, RoundedCornerShape(size * .3f), onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = if (active) scheme.onPrimary else scheme.onPrimaryContainer, modifier = Modifier.size(size * .5f)) }
}

/** A background whose corners and colour move. They are read while drawing, so that a new picture needs no new layout. */
private fun Modifier.roundBackground(corner: State<Dp>, color: State<Color>) = drawBehind {
    drawRoundRect(color.value, cornerRadius = CornerRadius(corner.value.toPx().coerceIn(0f, size.minDimension / 2)))
}

/** The day on a cookie, next to the greeting or the next event. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpressiveBriefCard(greeting: String, line: String, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.clip(CarDimens.ExpressivePanel).background(scheme.tertiaryContainer).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(72.dp).background(scheme.tertiary, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
            Text("${LocalDate.now().dayOfMonth}", style = MaterialTheme.typography.headlineMediumEmphasized, color = scheme.onTertiary)
        }
        Column(Modifier.weight(1f)) {
            Text(greeting, style = MaterialTheme.typography.titleLargeEmphasized, color = scheme.onTertiaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, style = MaterialTheme.typography.bodyMedium, color = scheme.onTertiaryContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** What is playing: the cover in a shape of its own, a wavy bar and buttons that change shape. Small places get a smaller cover. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpressiveMusicCard(now: NowPlaying?, app: CarApp?, modifier: Modifier, moving: Boolean, onOpen: (() -> Unit)?, onPrevious: () -> Unit, onPlayPause: () -> Unit, onNext: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier.clip(CarDimens.ExpressivePanel).background(scheme.secondaryContainer)
            .pressable(RecoilKind.Card, CarDimens.ExpressivePanel, enabled = onOpen != null) { onOpen?.invoke() }.padding(14.dp)
    ) {
        val small = maxHeight < 270.dp
        val smallCover = minOf(64.dp, maxHeight * .32f)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (small) {
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(now, app, Modifier.size(smallCover), MaterialShapes.Cookie9Sided.toShape(), badge = false)
                    Titles(now, app, Modifier.weight(1f), TextAlign.Start)
                }
            } else {
                Cover(now, app, Modifier.weight(1f).fillMaxWidth(), RoundedCornerShape(24.dp), badge = true)
                Titles(now, app, Modifier.fillMaxWidth(), TextAlign.Center)
            }
            now?.progress?.let { MediaProgress(it, null, moving) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val height = if (small) 48.dp else 56.dp
                PlayerButton(AppIcon.PREVIOUS, "Previous", now != null, height, main = false, Modifier.weight(1f), onPrevious)
                val playing = now?.playing == true
                PlayerButton(
                    if (playing) AppIcon.PAUSE else AppIcon.PLAY, if (playing) "Pause" else "Play",
                    now != null, height, main = true, Modifier.weight(1.5f), onPlayPause, pressedIn = playing
                )
                PlayerButton(AppIcon.NEXT, "Next", now != null, height, main = false, Modifier.weight(1f), onNext)
            }
        }
    }
}

@Composable
private fun Titles(now: NowPlaying?, app: CarApp?, modifier: Modifier, align: TextAlign) {
    val color = MaterialTheme.colorScheme.onSecondaryContainer
    Column(modifier) {
        Text(
            now?.title ?: if (app != null) "Nothing playing" else "No music app installed", Modifier.fillMaxWidth(), color = color,
            style = MaterialTheme.typography.titleMediumEmphasized, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (!now?.artist.isNullOrEmpty()) {
            Text(now!!.artist, Modifier.fillMaxWidth(), color = color, style = MaterialTheme.typography.bodyMedium, textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Cover(now: NowPlaying?, app: CarApp?, modifier: Modifier, shape: Shape, badge: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.clip(shape).background(scheme.secondary), contentAlignment = Alignment.Center) {
        if (now?.art != null) Image(now.art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(AppIcon.MUSIC.painter(), null, tint = scheme.onSecondary, modifier = Modifier.fillMaxSize(.45f))
        if (badge && app != null) Image(app.icon, app.label, Modifier.align(Alignment.TopEnd).padding(10.dp).size(32.dp))
    }
}

/** @param pressedIn squarer corners, which is how Material shows that something is on */
@Composable
private fun PlayerButton(
    icon: AppIcon, label: String, enabled: Boolean, height: Dp, main: Boolean, modifier: Modifier, onClick: () -> Unit, pressedIn: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val alpha = if (enabled) 1f else .38f
    val corner = animateDpAsState(if (pressedIn) 16.dp else height / 2, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "corner")
    val color = animateColorAsState((if (main) scheme.primary else scheme.surfaceBright).copy(alpha = alpha), MaterialTheme.motionScheme.defaultEffectsSpec(), label = "color")
    Box(
        modifier.height(height).roundBackground(corner, color)
            .pressable(RecoilKind.Button, RoundedCornerShape(if (main) 16.dp else height / 2), enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon.painter(), label, tint = (if (main) scheme.onPrimary else scheme.onSurface).copy(alpha = alpha), modifier = Modifier.size(height * .52f)) }
}

/** Different for every person, and the same each time. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun avatarShape(id: Long): Shape {
    val shapes = listOf(
        MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Cookie4Sided,
        MaterialShapes.Cookie6Sided, MaterialShapes.Pentagon, MaterialShapes.Cookie12Sided, MaterialShapes.Clover8Leaf
    )
    return shapes[(id % shapes.size).toInt().let { if (it < 0) it + shapes.size else it }].toShape()
}

/** Apps on one large shape, for the page that stands in for them. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpressiveAppShape(apps: List<CarApp>) {
    Box(Modifier.size(132.dp).background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie12Sided.toShape()), contentAlignment = Alignment.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val size = when (apps.size) { 1 -> 64.dp; 2 -> 46.dp; else -> 32.dp }
            for (app in apps) Image(app.icon, null, Modifier.size(size))
        }
    }
}

/**
 * Material's wavy progress bar: a 4dp line with waves of 40dp, a gap, the rest of the track and a dot
 * at its end. Drawn here instead of with the library's own, which redraws more often than the car
 * shows pictures, and each of them has to be encoded.
 */
internal fun DrawScope.drawWavyBar(fraction: Float, color: Color, track: Color, swell: Float, seconds: Float) {
    val line = 5.dp.toPx()
    val middle = size.height / 2
    val end = line / 2 + (size.width - line) * fraction
    val wave = Path()
    val length = 40.dp.toPx()
    val height = 4.dp.toPx() * swell
    var x = line / 2
    wave.moveTo(x, middle + height * sin(2 * PI * (x / length - seconds * .6f)).toFloat())
    while (x < end) {
        x = minOf(x + 2.dp.toPx(), end)
        wave.lineTo(x, middle + height * sin(2 * PI * (x / length - seconds * .6f)).toFloat())
    }
    drawPath(wave, color, style = Stroke(line, cap = StrokeCap.Round))
    val rest = end + line + 4.dp.toPx()
    if (rest < size.width - line / 2) drawLine(track, Offset(rest, middle), Offset(size.width - line / 2, middle), line, StrokeCap.Round)
    drawCircle(color, 2.dp.toPx(), Offset(size.width - line / 2, middle))
}
