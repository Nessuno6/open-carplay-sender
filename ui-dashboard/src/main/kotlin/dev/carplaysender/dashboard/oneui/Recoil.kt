// One UI "recoil" press feedback [DECODED sesl_recoil_*]: scale down in 100ms (linear), release in 350ms (0.22,0.25,0,1),
// with a pressed overlay (#1A000000 light / #33FFFFFF dark). Apply to EVERY tappable.
package dev.carplaysender.dashboard.oneui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

enum class RecoilKind(val scale: Float) { Button(0.96f), Card(0.98f), List(0.99f) }

/**
 * Clickable with One UI recoil. The overlay is clipped to [shape].
 * Example: Modifier.recoilClickable(RecoilKind.Card, OneUiShapes.Card) { open() }
 */
fun Modifier.recoilClickable(
    kind: RecoilKind = RecoilKind.Button,
    shape: Shape,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val scale = remember { Animatable(1f) }
    val overlay = remember { Animatable(0f) }
    val pressedColor = OneUi.colors.pressed
    var focused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(interaction) {
        interaction.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> {
                    launch { scale.animateTo(kind.scale, tween(OneUiDuration.RecoilPress, easing = LinearEasing)) }
                    launch { overlay.animateTo(1f, tween(OneUiDuration.RecoilPress, easing = LinearEasing)) }
                }
                is FocusInteraction.Focus -> focused = true
                is FocusInteraction.Unfocus -> focused = false
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    launch { scale.animateTo(1f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default)) }
                    launch { overlay.animateTo(0f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default)) }
                }
            }
        }
    }
    this
        .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .drawWithContent {
            drawContent()
            if (overlay.value > 0f) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, pressedColor.copy(alpha = pressedColor.alpha * overlay.value))
            }
            // Only keys and the car's knob move focus here; touch never does.
            if (focused && windowFocused) {
                // White on black shows on every background, including the accent colour. Half of each stroke is clipped.
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, Color.Black, style = Stroke(10.dp.toPx()))
                drawOutline(outline, Color.White, style = Stroke(6.dp.toPx()))
            }
        }
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = role, onClick = onClick)
}

/** For custom gesture handlers: just the scale part, driven by your own pressed state. */
@Composable
fun rememberRecoilScale(pressed: Boolean, kind: RecoilKind = RecoilKind.Button): Float {
    val s = remember { Animatable(1f) }
    LaunchedEffect(pressed) {
        if (pressed) s.animateTo(kind.scale, tween(OneUiDuration.RecoilPress, easing = LinearEasing))
        else s.animateTo(1f, tween(OneUiDuration.RecoilRelease, easing = OneUiEasing.Default))
    }
    return s.value
}
