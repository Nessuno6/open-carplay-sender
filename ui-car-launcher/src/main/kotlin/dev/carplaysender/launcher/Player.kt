package dev.carplaysender.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Stands for our own music card wherever an app's package is expected. */
const val PLAYER_APP = "dev.carplaysender.car.player"

/** The home page's music card in a window of its own, for places too small for a music app. */
class PlayerActivity : CarActivity() {
    override fun onBack() = finishAndRemoveTask()

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) {
        val state by host.state.collectAsStateWithLifecycle()
        val settings by CarPreferences.get(LocalContext.current).settings.collectAsStateWithLifecycle()
        Box(Modifier.fillMaxSize().background(CarColors.Page).padding(6.dp)) {
            MusicCard(host, state, catalog?.musicApp(settings), Modifier.fillMaxSize(), onScreen = PLAYER_APP in state.visibleApps)
        }
    }
}

/** Of three apps the second and third are small, so a music app there becomes the music card. */
fun SplitApps.withPlayer(catalog: AppCatalog?): SplitApps {
    if (third == null) return this
    fun small(app: String) = if (catalog?.musicApps?.any { it.packageName == app } == true) PLAYER_APP else app
    val newSecond = small(second)
    // There is one card only; a second music app stays itself.
    return copy(second = newSecond, third = if (newSecond == PLAYER_APP) third else small(third))
}
