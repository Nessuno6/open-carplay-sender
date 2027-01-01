package dev.carplaysender.dashboard.oneui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One UI's round tick: an empty gray circle, or filled with the accent blue and a white tick. */
@Composable
fun OneUiTick(ticked: Boolean, modifier: Modifier = Modifier) {
    val fill by animateFloatAsState(if (ticked) 1f else 0f, tween(OneUiDuration.Switch, easing = OneUiEasing.Default), label = "tick")
    val blue = OneUi.colors.accent
    val gray = OneUi.colors.onSurfaceTertiary
    Canvas(modifier.size(24.dp)) {
        val line = 1.8.dp.toPx()
        val radius = size.minDimension / 2 - 1.dp.toPx()
        if (fill < 1f) drawCircle(gray, radius - line / 2, style = Stroke(line))
        if (fill > 0f) {
            drawCircle(blue, radius * fill)
            val mark = Path().apply {
                moveTo(size.width * .30f, size.height * .52f)
                lineTo(size.width * .44f, size.height * .66f)
                lineTo(size.width * .71f, size.height * .37f)
            }
            drawPath(mark, Color.White, alpha = fill, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** A row to tick. @param single one of several, of which only one can be ticked */
@Composable
fun OneUiTickRow(title: String, ticked: Boolean, modifier: Modifier = Modifier, summary: String? = null, single: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = if (summary != null) OneUiDimens.ListRowDouble else OneUiDimens.ListRowSingle)
            .semantics(mergeDescendants = true) { role = if (single) Role.RadioButton else Role.Checkbox; selected = ticked }
            .recoilClickable(RecoilKind.List, RectangleShape, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        OneUiTick(ticked)
        Column(Modifier.weight(1f)) {
            Text(title, style = OneUi.type.listPrimary, color = OneUi.colors.onSurface)
            if (summary != null) Text(summary, style = OneUi.type.listSecondary, color = OneUi.colors.onSurfaceVariant)
        }
    }
}

/** A small choice that fits next to others, such as 70%. Only one of them can be ticked. */
@Composable
fun OneUiTickOption(text: String, ticked: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 48.dp).semantics(mergeDescendants = true) { role = Role.RadioButton; selected = ticked }
            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onClick).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OneUiTick(ticked)
        Text(text, style = OneUi.type.body, color = OneUi.colors.onSurface)
    }
}
