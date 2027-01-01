package dev.carplaysender.launcher

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.oneui.OneUiTheme
import kotlinx.coroutines.flow.map

/** A window of the launcher. Meaningless without a car display, so it closes when there is none. */
abstract class CarActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this) { onBack() }
        setContent {
            val host by CarLauncher.host.collectAsStateWithLifecycle()
            val catalog by AppCatalog.current.collectAsStateWithLifecycle()
            host?.let { current ->
                val dark = current.state.map { it.dark }.collectAsStateWithLifecycle(current.state.value.dark).value
                LaunchedEffect(dark) { if (!seeThrough) window.setBackgroundDrawable(ColorDrawable(carPageColor(dark))) }
                OneUiTheme(darkTheme = dark) { Content(current, catalog) }
            }
        }
    }

    private val seeThrough: Boolean by lazy {
        theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent)).use { it.getBoolean(0, false) }
    }

    override fun onStart() {
        super.onStart()
        if (CarLauncher.host.value == null) finish()
    }

    /** The launcher stays; only its pages react to Back. */
    protected open fun onBack() = Unit

    @Composable
    protected abstract fun Content(host: CarLauncherHost, catalog: AppCatalog?)
}

class SidebarActivity : CarActivity() {
    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) = Sidebar(host, catalog)
}

class HomeActivity : CarActivity() {
    override fun onBack() {
        CarLauncher.host.value?.show(CarPage.HOME)
    }

    @Composable
    override fun Content(host: CarLauncherHost, catalog: AppCatalog?) = CarHome(host, catalog)
}
