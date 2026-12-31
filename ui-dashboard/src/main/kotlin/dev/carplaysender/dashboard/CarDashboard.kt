package dev.carplaysender.dashboard

import android.content.Context
import android.os.BatteryManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiCapsuleButton
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.OneUiStatTile
import dev.carplaysender.dashboard.oneui.OneUiTheme
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import kotlin.math.cos
import kotlin.math.sin

/** The picture sent to the car: a clock, session details and a pad for checking touch. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CarDashboard(state: DashboardState) {
    val inputMode = LocalInputModeManager.current
    SideEffect { state.leaveTouchMode = { inputMode.requestInputMode(InputMode.Keyboard) } }
    OneUiTheme(darkTheme = state.night) {
        BoxWithConstraints(Modifier.fillMaxSize().background(OneUi.colors.background).padding(16.dp)) {
            if (maxWidth >= 600.dp) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tiles(state, Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
                    TestPad(state, Modifier.weight(1.4f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tiles(state, Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()))
                    TestPad(state, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun Tiles(state: DashboardState, modifier: Modifier) {
    val context = LocalContext.current
    val now by produceState(Date()) {
        while (true) {
            value = Date()
            delay(1000 - System.currentTimeMillis() % 1000)
        }
    }
    val battery by produceState(batteryPercent(context)) {
        while (true) {
            delay(30_000)
            value = batteryPercent(context)
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OneUiStatTile(
            caption = DateFormat.getDateInstance(DateFormat.FULL).format(now),
            value = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(now),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OneUiStatTile("Phone battery", "$battery%", modifier = Modifier.weight(1f))
            OneUiStatTile("Button presses", "${state.taps}", modifier = Modifier.weight(1f))
        }
        Column(
            Modifier.fillMaxWidth().clip(OneUiShapes.Card).background(OneUi.colors.surface).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column {
                Text(state.receiverName, style = OneUi.type.listPrimary, color = OneUi.colors.onSurface)
                Text(state.displaySummary, style = OneUi.type.listSecondary, color = OneUi.colors.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text("Last key or knob: ${state.lastInput}", style = OneUi.type.listSecondary, color = OneUi.colors.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OneUiCapsuleButton("Count a press", Modifier.weight(1f)) { state.taps++ }
                OneUiCapsuleButton(if (state.night) "Use light" else "Use dark", Modifier.weight(1f)) { state.night = !state.night }
            }
            OneUiCapsuleButton(if (state.motionTest) "Stop motion test" else "Start motion test", Modifier.fillMaxWidth()) {
                state.motionTest = !state.motionTest
            }
        }
    }
}

@Composable
private fun TestPad(state: DashboardState, modifier: Modifier) = if (state.motionTest) MotionPad(modifier) else TouchPad(modifier)

/** Moves on every display frame, so the stream's real frame rate and smoothness can be judged. */
@Composable
private fun MotionPad(modifier: Modifier) {
    val turn by rememberInfiniteTransition(label = "motion test")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2_000, easing = LinearEasing)), label = "turn")
    val ink = OneUi.colors.accent
    Canvas(modifier.clip(OneUiShapes.Card).background(OneUi.colors.surface)) {
        val angle = turn * 2 * Math.PI
        val radius = size.minDimension * 0.35f
        drawCircle(ink, 28.dp.toPx(), center + Offset((cos(angle) * radius).toFloat(), (sin(angle) * radius).toFloat()))
    }
}

private class FingerTrail(val pointer: PointerId) {
    val points = mutableStateListOf<Offset>()
}

/** Draws what each finger does, so touch position, dragging and multi-touch can be checked by eye. */
@Composable
private fun TouchPad(modifier: Modifier) {
    val strokes = remember { mutableStateListOf<FingerTrail>() }
    val colors = OneUi.colors
    val inks = listOf(colors.accent, colors.positive)
    Box(modifier.clip(OneUiShapes.Card).background(colors.surface)) {
        if (strokes.isEmpty()) {
            Column(Modifier.padding(18.dp)) {
                Text("Touch test", style = OneUi.type.sectionHeader, color = colors.onSurface)
                Text("Draw here with one or two fingers.", style = OneUi.type.listSecondary, color = colors.onSurfaceVariant)
            }
        }
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    strokes.clear()
                    strokes += FingerTrail(awaitFirstDown().let { down -> down.id }).also { it.points += currentEvent.changes.first().position }
                    do {
                        val event = awaitPointerEvent()
                        for (change in event.changes) {
                            val stroke = strokes.firstOrNull { it.pointer == change.id } ?: FingerTrail(change.id).also(strokes::add)
                            if (stroke.points.size < 2_000) stroke.points += change.position
                            change.consume()
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
        ) {
            strokes.forEachIndexed { index, stroke ->
                val ink = inks[index % inks.size]
                val path = Path()
                stroke.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
                drawPath(path, ink, style = Stroke(8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                stroke.points.lastOrNull()?.let { drawCircle(ink, 12.dp.toPx(), it) }
            }
        }
    }
}

private fun batteryPercent(context: Context): Int =
    context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
