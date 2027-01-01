package dev.carplaysender.launcher

import dev.carplaysender.dashboard.style.AppIcon
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.painter.Painter
import dev.carplaysender.dashboard.style.MaterialGlyphs
import android.os.Bundle
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUiGray
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

/** The bar DeX keeps below everything: all apps, a few pinned ones, and the navigation keys. */
class TaskbarActivity : CarActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keys and the knob belong to the apps; the sidebar and the car's own buttons do the same things.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) = Taskbar(host, catalog)
}

@Composable
internal fun Taskbar(host: CarLauncherHost, catalog: AppCatalog?) {
    val settings by CarPreferences.get(LocalContext.current).settings.collectAsStateWithLifecycle()
    val state by host.state.collectAsStateWithLifecycle()
    BoxWithConstraints(
        Modifier.fillMaxSize().background(CarColors.Page).padding(top = CarDimens.TaskbarGap, end = CarDimens.Margin, bottom = CarDimens.Margin)
            .clip(CircleShape).background(CarColors.Sidebar).padding(horizontal = 12.dp)
    ) {
        // In the middle like DeX, unless the navigation keys would be in the way.
        val room = ((maxWidth - KeyWidth * 4) / KeyWidth).toInt().coerceAtLeast(0)
        val combos = settings.combos.mapNotNull { combo -> combo.apps(catalog, settings)?.let { combo to it } }.take(room)
        val pinned = catalog?.pinnedApps(settings).orEmpty().take(room - combos.size)
        val centred = maxWidth / 2 >= KeyWidth * (pinned.size + combos.size + 1) / 2 + KeyWidth * 3
        Row(Modifier.align(if (centred) Alignment.Center else Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Key("All apps", { host.show(CarPage.APPS) }) {
                Icon(AppIcon.APPS.painter(), null, tint = Style.colors.onSurface, modifier = Modifier.size(26.dp))
            }
            for (app in pinned) {
                Key(app.label, { host.open(app.packageName) }) { Image(app.icon, null, Modifier.size(32.dp)) }
            }
            for ((combo, split) in combos) {
                val apps = split.all.mapNotNull { catalog?.find(it) }
                Key(apps.joinToString(" and ") { it.label }, { host.openCombo(combo) }, selected = state.split == split.withPlayer(catalog)) { ComboIcon(apps, 26.dp) }
            }
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            Key("Last app", host::openLast) { Glyph(MaterialGlyphs.recents) { lines(it) } }
            Key("Home", host::home) { Glyph(MaterialGlyphs.home) { roundedSquare(it) } }
            Key("Back", host::back) { Glyph(MaterialGlyphs.back, 40.dp) { chevron(it) } }
        }
    }
}

@Composable
private fun Key(label: String, onClick: () -> Unit, selected: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier.size(width = KeyWidth, height = KeyHeight).semantics { contentDescription = label }
            .pressable(RecoilKind.Button, CircleShape, onClick = onClick)
            .padding(vertical = 4.dp).background(if (selected) Style.colors.selectedCapsule else Color.Transparent, CircleShape),
        contentAlignment = Alignment.Center, content = content
    )
}

@Composable
private fun Glyph(material: Painter, materialSize: Dp = 20.dp, draw: DrawScope.(Color) -> Unit) {
    if (Style.expressive) return Icon(material, null, Modifier.size(materialSize), tint = Style.colors.onSurface)
    val color = if (Style.colors.isDark) OneUiGray.G15 else OneUiGray.G80
    Canvas(Modifier.size(18.dp)) { draw(color) }
}

private val KeyWidth = 56.dp
private val KeyHeight = CarDimens.Taskbar - CarDimens.TaskbarGap - CarDimens.Margin

private fun DrawScope.lines(color: Color) {
    for (x in listOf(.16f, .5f, .84f)) {
        drawLine(color, Offset(size.width * x, size.height * .12f), Offset(size.width * x, size.height * .88f), 2.dp.toPx(), StrokeCap.Round)
    }
}

private fun DrawScope.roundedSquare(color: Color) {
    val inset = size.width * .08f
    drawRoundRect(
        color, Offset(inset, inset), Size(size.width - inset * 2, size.height - inset * 2),
        CornerRadius(5.5.dp.toPx()), Stroke(2.dp.toPx())
    )
}

private fun DrawScope.chevron(color: Color) {
    val path = Path().apply {
        moveTo(size.width * .68f, size.height * .1f)
        lineTo(size.width * .28f, size.height * .5f)
        lineTo(size.width * .68f, size.height * .9f)
    }
    drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}
