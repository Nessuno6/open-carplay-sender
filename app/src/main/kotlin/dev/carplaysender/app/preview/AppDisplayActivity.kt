package dev.carplaysender.app.preview

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.app.R
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiCapsuleButton
import dev.carplaysender.dashboard.oneui.OneUiCardGroup
import dev.carplaysender.dashboard.oneui.OneUiChip
import dev.carplaysender.dashboard.oneui.OneUiDimens
import dev.carplaysender.dashboard.oneui.OneUiListRow
import dev.carplaysender.dashboard.oneui.OneUiSectionLabel
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.OneUiTheme
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.shizuku.ShizukuState

/** The car screen, shown and touched on the phone: for trying the launcher without a car. */
class AppDisplayActivity : ComponentActivity() {
    private val model by viewModels<AppDisplayViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { OneUiTheme { AppDisplayScreen(model, onBack = ::finish) } }
    }

    override fun onResume() {
        super.onResume()
        model.recheck()
    }
}

@Composable
private fun AppDisplayScreen(model: AppDisplayViewModel, onBack: () -> Unit) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val shizuku by model.shizuku.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().background(OneUi.colors.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().height(OneUiDimens.ToolbarHeight).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).recoilClickable(RecoilKind.Button, CircleShape, onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.oui_fallback_chevron_left), "Back", tint = OneUi.colors.onSurface, modifier = Modifier.size(24.dp))
            }
            Text("Car screen preview", style = OneUi.type.subpageTitle, color = OneUi.colors.onSurface)
        }
        if (ui.carConnected) {
            Box(Modifier.padding(horizontal = 10.dp)) {
                OneUiCardGroup { OneUiListRow("The car screen is in use", summary = "Disconnect from the car to use the preview.", showDivider = false) }
            }
            return@Column
        }
        if (shizuku !is ShizukuState.Ready) {
            val context = LocalContext.current
            ShizukuSetup(
                state = shizuku,
                onAllow = model::requestPermission,
                onOpenShizuku = {
                    val launch = context.packageManager.getLaunchIntentForPackage(dev.carplaysender.shizuku.ShizukuAccess.SHIZUKU_PACKAGE)
                    if (launch != null) {
                        context.startActivity(launch)
                    } else {
                        context.startActivity(
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(dev.carplaysender.shizuku.ShizukuAccess.SHIZUKU_DOWNLOAD_URL)
                            )
                        )
                    }
                }
            )
            return@Column
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth >= 600.dp) {
                Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1.6f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) { CarScreen(model) }
                    Controls(ui, model, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize().padding(horizontal = 10.dp)) {
                    CarScreen(model)
                    Controls(ui, model, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun ShizukuSetup(state: ShizukuState, onAllow: () -> Unit, onOpenShizuku: () -> Unit) {
    val (title, summary) = when (state) {
        ShizukuState.NotInstalled -> "Shizuku is required" to "Install and start the Shizuku app so CarPlay Sender can run your apps on the car screen."
        ShizukuState.NotRunning -> "Shizuku isn't running" to "Open the Shizuku app and start it, then come back here."
        ShizukuState.NeedsPermission -> "Allow access to Shizuku" to "It lets this app open other apps on a separate screen and pass on the car's touches."
        ShizukuState.Denied -> "Shizuku access was denied" to "Allow CarPlay Sender in the Shizuku app under Authorized applications."
        else -> "Connecting to Shizuku" to "This takes a moment."
    }
    val actionLabel = when (state) {
        ShizukuState.NotInstalled -> "Get Shizuku"
        ShizukuState.NotRunning, ShizukuState.Denied -> "Open Shizuku"
        ShizukuState.NeedsPermission -> "Allow Shizuku"
        else -> null
    }
    Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OneUiCardGroup {
            OneUiListRow(title, summary = summary, showDivider = false)
            if (actionLabel != null) {
                Box(Modifier.fillMaxWidth().padding(16.dp)) {
                    OneUiCapsuleButton(
                        actionLabel,
                        Modifier.fillMaxWidth(),
                        onClick = if (state == ShizukuState.NeedsPermission) onAllow else onOpenShizuku
                    )
                }
            }
        }
    }
}

/** The virtual display's picture. Touches go through the same HID path the car uses. */
@SuppressLint("ClickableViewAccessibility") // mirrors another display; that display's apps handle accessibility
@Composable
private fun CarScreen(model: AppDisplayViewModel) {
    AndroidView(
        factory = { context ->
            SurfaceView(context).apply {
                holder.setFixedSize(AppDisplayViewModel.WIDTH, AppDisplayViewModel.HEIGHT)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = Unit
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = model.setSurface(holder.surface)
                    override fun surfaceDestroyed(holder: SurfaceHolder) = model.setSurface(null)
                })
                setOnTouchListener { view, event ->
                    model.touch(event, view.width, view.height)
                    true
                }
            }
        },
        modifier = Modifier.fillMaxWidth().aspectRatio(AppDisplayViewModel.WIDTH / AppDisplayViewModel.HEIGHT.toFloat()).clip(OneUiShapes.TileSmall)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(ui: PreviewUi, model: AppDisplayViewModel, modifier: Modifier) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var calendar by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) }
    val askCalendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { calendar = it }
    Column(modifier.verticalScroll(rememberScrollState()).padding(top = 10.dp, bottom = 24.dp)) {
        OneUiCardGroup {
            OneUiListRow("Car controls", value = "${ui.stats.accepted} inputs accepted, ${ui.stats.refused} refused", summary = ui.problem)
            FlowRow(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OneUiCapsuleButton("Home") { model.press(CarButton.HOME) }
                OneUiCapsuleButton("Back") { model.press(CarButton.BACK) }
                OneUiCapsuleButton("Knob left") { model.turnKnob(-1) }
                OneUiCapsuleButton("Knob right") { model.turnKnob(1) }
                OneUiCapsuleButton("Select") { model.press(CarButton.SELECT) }
                OneUiCapsuleButton("To sidebar") { model.nudge(left = true) }
                OneUiCapsuleButton("To app") { model.nudge(left = false) }
            }
        }
        OneUiSectionLabel("Size of content (restarts the display)")
        Row {
            listOf(160 to "Small", 200 to "Medium", 240 to "Large").forEach { (dpi, label) ->
                OneUiChip(label, selected = settings.baseDpi == dpi) { model.setBaseDpi(dpi) }
            }
        }
        OneUiSectionLabel("Home page")
        OneUiCardGroup {
            OneUiListRow(
                "Next calendar event", summary = if (calendar) "Shown on the car's home page" else "Tap to allow reading your calendar",
                showDivider = false, onClick = if (calendar) null else ({ askCalendar.launch(Manifest.permission.READ_CALENDAR) })
            )
        }
    }
}
