package dev.carplaysender.launcher

import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable
import kotlin.math.hypot

/**
 * The handle between two apps. Its window normally covers just the gap between them.
 * - Dragging expands the window over both apps so the preview follows the finger smoothly, then
 *   resizes (or closes) the apps on release.
 * - Tapping opens a floating One UI action pill over the handle to swap the two apps.
 */
class SplitHandleActivity : CarActivity() {
    private var dragged by mutableStateOf<Float?>(null)
    private var menuOpen by mutableStateOf(false)
    private var touchActive = false
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var touchSlop = 24f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat().coerceAtLeast(16f)
        // Keys and the knob belong to the apps.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    override fun onPause() {
        super.onPause()
        val wasExpanded = dragged != null || menuOpen
        dragged = null
        menuOpen = false
        touchActive = false
        dragging = false
        if (wasExpanded) CarLauncher.host.value?.dragSplit(false)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val host = CarLauncher.host.value ?: return true
        // When the floating swap pill is open, let Compose dispatch clicks to the pill or backdrop.
        if (menuOpen) return super.dispatchTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                touchActive = true
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touchActive) return true
                if (!dragging && hypot(event.rawX - downX, event.rawY - downY) >= touchSlop) {
                    dragging = true
                    dragged = host.splitFractionAt(event.rawX, event.rawY)
                    host.dragSplit(true)
                } else if (dragging) {
                    dragged = host.splitFractionAt(event.rawX, event.rawY)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                    dragged = null
                    host.resizeSplit(host.splitFractionAt(event.rawX, event.rawY))
                } else if (touchActive) {
                    menuOpen = true
                    host.dragSplit(true)
                }
                touchActive = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    dragged = null
                    host.dragSplit(false)
                }
                touchActive = false
            }
        }
        return true
    }

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) {
        val state by host.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.split) { if (state.split == null) finishAndRemoveTask() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val stacked = state.stacked
            val fraction = dragged
            // The window takes a moment to grow, until then it only shows the gap.
            val grown = if (stacked) maxHeight > GAP * 2 else maxWidth > GAP * 2
            when {
                menuOpen && grown -> {
                    val start = ((if (stacked) maxHeight else maxWidth) - GAP) * state.splitFraction
                    // Invisible dismiss backdrop covering both live split apps.
                    // Tiny non-zero alpha guarantees touch interception across the entire overlay.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.01f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                menuOpen = false
                                host.dragSplit(false)
                            }
                    )
                    Bar(
                        stacked,
                        if (stacked) Modifier.offset(y = start).fillMaxWidth().height(GAP)
                        else Modifier.offset(x = start).fillMaxHeight().width(GAP)
                    )
                    val pillW = 68.dp
                    val pillH = 56.dp
                    val pillX = if (stacked) {
                        (maxWidth - pillW) / 2
                    } else {
                        (start + GAP / 2 - pillW / 2).coerceIn(12.dp, (maxWidth - pillW - 12.dp).coerceAtLeast(12.dp))
                    }
                    val pillY = if (stacked) {
                        (start + GAP / 2 - pillH / 2).coerceIn(12.dp, (maxHeight - pillH - 12.dp).coerceAtLeast(12.dp))
                    } else {
                        (maxHeight - pillH) / 2
                    }
                    SwapPill(
                        Modifier.offset(x = pillX, y = pillY).size(pillW, pillH),
                        onSwap = {
                            menuOpen = false
                            host.swapSplit()
                        }
                    )
                }
                fraction != null && grown -> {
                    val split = state.split
                    val start = ((if (stacked) maxHeight else maxWidth) - GAP) * fraction
                    val first = if (stacked) Modifier.fillMaxWidth().height(start) else Modifier.fillMaxHeight().width(start)
                    val rest = (if (stacked) maxHeight else maxWidth) - GAP - start
                    Cover(catalog?.find(split?.first), first)
                    Cover(
                        catalog?.find(split?.second),
                        if (stacked) Modifier.offset(y = start + GAP).fillMaxWidth().height(rest)
                        else Modifier.offset(x = start + GAP).fillMaxHeight().width(rest)
                    )
                    Bar(
                        stacked,
                        if (stacked) Modifier.offset(y = start).fillMaxWidth().height(GAP)
                        else Modifier.offset(x = start).fillMaxHeight().width(GAP)
                    )
                }
                else -> Bar(stacked, Modifier.fillMaxSize())
            }
        }
    }

    companion object {
        /** Wide enough to grab in a moving car. */
        val GAP = 24.dp
    }
}

@Composable
private fun SwapPill(modifier: Modifier, onSwap: () -> Unit) {
    Box(
        modifier
            .shadow(12.dp, CircleShape)
            .clip(CircleShape)
            .background(CarColors.Card)
            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .recoilClickable(RecoilKind.Button, CircleShape, onClick = onSwap),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painterResource(R.drawable.oui_ic_swap_horiz),
            contentDescription = "Swap apps",
            tint = OneUi.colors.onSurface,
            modifier = Modifier.size(30.dp)
        )
    }
}

@Composable
private fun Bar(stacked: Boolean, modifier: Modifier) {
    Box(modifier.background(CarColors.SidebarTop), contentAlignment = Alignment.Center) {
        Box(Modifier.size(if (stacked) 56.dp else 5.dp, if (stacked) 5.dp else 56.dp).clip(OneUiShapes.Capsule).background(OneUi.colors.onSurface))
    }
}

/** Hides an app that still has its old size. */
@Composable
private fun Cover(app: CarApp?, modifier: Modifier) {
    Box(modifier.clip(OneUiShapes.Card).background(CarColors.Card), contentAlignment = Alignment.Center) {
        if (app != null) Image(app.icon, app.label, Modifier.size(72.dp))
    }
}
