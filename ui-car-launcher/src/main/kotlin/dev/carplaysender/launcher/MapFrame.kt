package dev.carplaysender.launcher

import android.os.Bundle
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.oneui.recoilClickable

/*
 * The live map on the home page is another app's window: it cannot be drawn on or given round
 * corners, and a window over it would vanish behind it at the first touch. So two narrow windows
 * above and below it complete the card, without overlapping it.
 */

/** Closes itself once the home page shows no live map; it would lie over the cards otherwise. */
abstract class MapFrameActivity : CarActivity() {
    @Composable
    final override fun Content(host: CarLauncherHost, catalog: AppCatalog?) {
        val state by host.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.homeMapEmbedded) { if (!state.homeMapEmbedded) finishAndRemoveTask() }
        Part(host)
    }

    @Composable
    protected abstract fun Part(host: CarLauncherHost)
}

class MapTopActivity : MapFrameActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) // nothing in it reacts to keys
    }

    @Composable
    override fun Part(host: CarLauncherHost) = MapTop()
}

class MapBarActivity : MapFrameActivity() {
    @Composable
    override fun Part(host: CarLauncherHost) = MapBar(host)
}

@Composable
internal fun MapTop() {
    Box(Modifier.fillMaxSize().background(CarColors.Page).padding(top = CarDimens.Margin).clip(RoundedCornerShape(topStart = CarDimens.Radius, topEnd = CarDimens.Radius)).background(CarColors.MapCard))
}

@Composable
internal fun MapBar(host: CarLauncherHost) {
    Box(
        Modifier.fillMaxSize().background(CarColors.Page).padding(bottom = CarDimens.Margin).clip(RoundedCornerShape(bottomStart = CarDimens.Radius, bottomEnd = CarDimens.Radius)).background(CarColors.MapCard)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) { PlaceShortcuts(host) }
}

/** The Home and Office capsule of Samsung Auto's map card. */
@Composable
internal fun PlaceShortcuts(host: CarLauncherHost, modifier: Modifier = Modifier) {
    Row(modifier.clip(CarDimens.Panel).background(CarColors.Shortcuts), verticalAlignment = Alignment.CenterVertically) {
        Shortcut(R.drawable.oui_fallback_home, "Home") { host.navigateTo(Place.HOME) }
        Box(Modifier.width(1.dp).height(20.dp).background(OneUi.colors.onSurfaceVariant.copy(alpha = .6f)))
        Shortcut(R.drawable.ic_office, "Office") { host.navigateTo(Place.WORK) }
    }
}

@Composable
private fun Shortcut(icon: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 50.dp).recoilClickable(RecoilKind.Button, CarDimens.Panel, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(icon), null, tint = OneUi.colors.onSurface, modifier = Modifier.size(24.dp))
        Text(label, style = OneUi.type.listPrimary, color = OneUi.colors.onSurface, modifier = Modifier.padding(start = 10.dp), maxLines = 1)
    }
}
