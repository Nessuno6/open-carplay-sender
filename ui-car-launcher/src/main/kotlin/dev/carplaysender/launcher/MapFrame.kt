package dev.carplaysender.launcher

import android.os.Bundle
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/*
 * The live map on the home page is another app's window, and a window over it would vanish behind it
 * at the first touch. It fills its card; two narrow windows cover the margins above and below, where
 * apps further down would show otherwise.
 */

/** Closes itself once the home page shows no live map; it would lie over the cards otherwise. */
abstract class MapFrameActivity : CarActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) // nothing in it reacts to keys
    }

    @Composable
    final override fun Content(host: CarLauncherHost, catalog: AppCatalog?) {
        val state by host.state.collectAsStateWithLifecycle()
        LaunchedEffect(state.homeMapEmbedded) { if (!state.homeMapEmbedded) finishAndRemoveTask() }
        Box(Modifier.fillMaxSize().background(CarColors.Page))
    }
}

class MapTopActivity : MapFrameActivity()

class MapBarActivity : MapFrameActivity()
