package dev.carplaysender.app

import dev.carplaysender.dashboard.style.AppIcon
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.style.ActionButton

/** What the card tells about the car. */
internal enum class CarState { AWAY, CONNECTING, CONNECTED }

/** The car as the main thing on the screen: its shape turns into a loading indicator and then a sun while it connects. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ExpressiveCarCard(name: String, line: String, state: CarState, action: String, onAction: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val connected = state == CarState.CONNECTED
    val turn by animateFloatAsState(if (connected) 90f else 0f, MaterialTheme.motionScheme.slowSpatialSpec(), label = "connected")
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(48.dp), color = if (connected) scheme.tertiaryContainer else scheme.primaryContainer) {
        Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(148.dp), contentAlignment = Alignment.Center) {
                if (state == CarState.CONNECTING) {
                    ContainedLoadingIndicator(Modifier.size(148.dp), containerColor = scheme.primary, indicatorColor = scheme.onPrimary)
                } else {
                    val shape = if (connected) MaterialShapes.VerySunny else MaterialShapes.Cookie12Sided
                    Box(Modifier.size(148.dp).rotate(turn).background(if (connected) scheme.tertiary else scheme.primary, shape.toShape()))
                    Icon(AppIcon.CAR.painter(on = true), null, Modifier.size(64.dp), tint = if (connected) scheme.onTertiary else scheme.onPrimary)
                }
            }
            Text(
                name, style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 12.dp)
            )
            Text(line, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
            ActionButton(action, Modifier.fillMaxWidth(), main = state == CarState.AWAY, onClick = onAction)
        }
    }
}
