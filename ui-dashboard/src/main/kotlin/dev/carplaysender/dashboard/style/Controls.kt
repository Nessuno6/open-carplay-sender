package dev.carplaysender.dashboard.style

import dev.carplaysender.dashboard.oneui.OneUiLoader
import androidx.compose.material3.LoadingIndicator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.OneUiCapsuleButton
import dev.carplaysender.dashboard.oneui.OneUiCardGroup
import dev.carplaysender.dashboard.oneui.OneUiListRow
import dev.carplaysender.dashboard.oneui.OneUiSectionLabel
import dev.carplaysender.dashboard.oneui.OneUiTextButton
import dev.carplaysender.dashboard.oneui.OneUiTickOption
import dev.carplaysender.dashboard.oneui.OneUiTickRow
import dev.carplaysender.dashboard.oneui.RecoilKind

/*
 * What the screens are built from. Each draws itself as One UI or Material 3 Expressive.
 */

/** Rows that belong together: One UI's card, or Material's segmented list, where every row is a cell of its own. */
@Composable
fun CardGroup(modifier: Modifier = Modifier, cell: Color = Style.colors.surface, content: @Composable () -> Unit) {
    if (Style.expressive) SegmentedGroup(modifier, cell, content) else OneUiCardGroup(modifier) { content() }
}

/** Places its children below each other and paints a cell behind each, so that they need not know their neighbours. */
@Composable
private fun SegmentedGroup(modifier: Modifier, cell: Color, content: @Composable () -> Unit) {
    var cells by remember { mutableStateOf(emptyList<Pair<Int, Int>>()) }
    Layout(
        content,
        modifier.fillMaxWidth().clip(Style.shapes.card).drawBehind {
            for ((top, height) in cells) drawRoundRect(cell, Offset(0f, top.toFloat()), Size(size.width, height.toFloat()), CornerRadius(4.dp.toPx()))
        }
    ) { measurables, constraints ->
        val parts = measurables.map { it.measure(constraints.copy(minWidth = constraints.maxWidth, minHeight = 0)) }
        val gap = 2.dp.roundToPx()
        var y = 0
        val places = parts.map { part -> (y to part.height).also { if (part.height > 0) y += part.height + gap } }
        cells = places.filter { it.second > 0 }
        layout(constraints.maxWidth, (y - gap).coerceAtLeast(0)) { parts.forEachIndexed { i, part -> part.place(0, places[i].first) } }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    if (!Style.expressive) return OneUiSectionLabel(text, modifier)
    Text(text, modifier.padding(start = 16.dp, top = 24.dp, bottom = 10.dp), style = Style.type.sectionLabel, color = Style.colors.accent)
}

@Composable
fun ListRow(
    title: String, modifier: Modifier = Modifier, summary: String? = null, value: String? = null,
    leadingIcon: Painter? = null, leadingCircleColor: Color? = null, showDivider: Boolean = true,
    trailing: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null
) {
    if (!Style.expressive) return OneUiListRow(title, modifier, summary, value, leadingIcon, leadingCircleColor, showDivider, trailing, onClick)
    ExpressiveRow(
        modifier.then(if (onClick != null) Modifier.pressable(RecoilKind.List, CellShape, onClick = onClick) else Modifier), title, summary, value,
        leading = leadingIcon?.let { { RowIcon(it, strong = leadingCircleColor != null) } }, trailing = trailing
    )
}

private val CellShape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp)

@Composable
private fun ExpressiveRow(
    modifier: Modifier, title: String, summary: String?, value: String?, leading: (@Composable () -> Unit)?, trailing: (@Composable () -> Unit)?
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = if (summary != null || value != null) 72.dp else 60.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = Style.type.listPrimary, color = Style.colors.onSurface)
            if (value != null) Text(value, style = MaterialTheme.typography.labelLarge, color = Style.colors.accent)
            if (summary != null) Text(summary, style = Style.type.listSecondary, color = Style.colors.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

/** A symbol on one of Material's shapes; the strong one is for what the row group is about. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RowIcon(icon: Painter, strong: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).background(if (strong) scheme.primary else scheme.secondaryContainer, if (strong) MaterialShapes.Cookie9Sided.toShape() else MaterialShapes.Circle.toShape()),
        contentAlignment = Alignment.Center
    ) { Icon(icon, null, tint = if (strong) scheme.onPrimary else scheme.onSecondaryContainer, modifier = Modifier.size(24.dp)) }
}

/**
 * A row to tick.
 * @param single one of several, of which only one can be ticked
 * @param setting turns something on or off right away, which Material shows as a switch
 */
@Composable
fun TickRow(title: String, ticked: Boolean, modifier: Modifier = Modifier, summary: String? = null, single: Boolean = false, setting: Boolean = false, onClick: () -> Unit) {
    if (!Style.expressive) return OneUiTickRow(title, ticked, modifier, summary, single, onClick)
    val action = when {
        single -> modifier.selectable(ticked, role = Role.RadioButton, onClick = onClick)
        else -> modifier.toggleable(ticked, role = if (setting) Role.Switch else Role.Checkbox) { onClick() }
    }
    ExpressiveRow(
        action, title, summary, null,
        leading = if (setting) null else ({ if (single) RadioButton(ticked, onClick = null) else Checkbox(ticked, onCheckedChange = null) }),
        trailing = if (setting) ({ OnOff(ticked, onChange = null) }) else null
    )
}

/** A switch; null for [onChange] if the row around it reacts. */
@Composable
fun OnOff(on: Boolean, onChange: ((Boolean) -> Unit)?) {
    if (Style.expressive) Switch(on, onChange)
    else Switch(on, onChange, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Style.colors.accent))
}

/** A few short choices next to each other: One UI's ticks, or Material's connected buttons. */
@Composable
fun <T> Choices(options: List<Pair<T, String>>, selected: T?, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    if (!Style.expressive) {
        Row(modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            for ((option, label) in options) OneUiTickOption(label, ticked = option == selected) { onSelect(option) }
        }
        return
    }
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, (option, label) ->
            ToggleButton(
                checked = option == selected, onCheckedChange = { onSelect(option) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { role = Role.RadioButton }
            ) { Text(label, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** @param main the one thing to do here, which Material fills with the main colour */
@Composable
fun ActionButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, main: Boolean = true, onClick: () -> Unit) {
    if (!Style.expressive) return OneUiCapsuleButton(text, modifier, enabled, onClick)
    val height = ButtonDefaults.MediumContainerHeight
    val shapes = ButtonDefaults.shapesFor(height)
    val padding = ButtonDefaults.contentPaddingFor(height)
    val label: @Composable () -> Unit = { Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    if (main) Button(onClick, shapes, modifier.heightIn(min = height), enabled = enabled, contentPadding = padding) { label() }
    else FilledTonalButton(onClick, shapes, modifier.heightIn(min = height), enabled = enabled, contentPadding = padding) { label() }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (Style.expressive) TextButton(onClick, ButtonDefaults.shapes(), modifier) { Text(text) } else OneUiTextButton(text, modifier, onClick)
}

/** How far something is. */
@Composable
fun ProgressLine(progress: () -> Float, modifier: Modifier = Modifier) {
    if (Style.expressive) LinearWavyProgressIndicator(progress, modifier) else LinearProgressIndicator(progress, modifier, color = Style.colors.accent)
}

/** Something takes a moment, nobody knows how long. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Waiting(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
        if (Style.expressive) LoadingIndicator(Modifier.size(60.dp)) else OneUiLoader()
    }
}
