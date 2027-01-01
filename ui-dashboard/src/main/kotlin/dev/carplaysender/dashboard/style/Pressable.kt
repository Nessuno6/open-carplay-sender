package dev.carplaysender.dashboard.style

import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable

/** Clickable with the feedback of the style: One UI's recoil, or Material's ripple on a spring. Both show the car knob's focus. */
fun Modifier.pressable(kind: RecoilKind, shape: Shape, enabled: Boolean = true, role: Role? = Role.Button, onClick: () -> Unit): Modifier = composed {
    if (!Style.expressive) return@composed recoilClickable(kind, shape, enabled, role, onClick)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale = remember { Animatable(1f) }
    val release = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(interaction) {
        interaction.interactions.filterIsInstance<PressInteraction>().collectLatest { press ->
            if (press is PressInteraction.Press) scale.animateTo(kind.scale, tween(PRESS_MS))
            else {
                // A short tap is released before anything could be seen of it.
                if (scale.value > kind.scale) scale.animateTo(kind.scale, tween(PRESS_MS))
                scale.animateTo(1f, release)
            }
        }
    }
    val ring = MaterialTheme.colorScheme.primary
    val gap = MaterialTheme.colorScheme.surface
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    graphicsLayer { scaleX = scale.value; scaleY = scale.value }
        .clip(shape)
        .drawWithContent {
            drawContent()
            // Only keys and the car's knob move focus here; touch never does.
            if (focused && windowFocused) {
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(outline, gap, style = Stroke(11.dp.toPx()))
                drawOutline(outline, ring, style = Stroke(7.dp.toPx()))
            }
        }
        .clickable(interaction, ripple(), enabled = enabled, role = role, onClick = onClick)
}

private const val PRESS_MS = 90
