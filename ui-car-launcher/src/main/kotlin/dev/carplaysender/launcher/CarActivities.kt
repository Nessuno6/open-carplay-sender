package dev.carplaysender.launcher

import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.carplaysender.dashboard.style.AppStyle
import dev.carplaysender.dashboard.style.AppTheme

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
                val look by remember(current) { current.state.map { it.style to it.dark }.distinctUntilChanged() }
                    .collectAsStateWithLifecycle(current.state.value.let { it.style to it.dark })
                val (style, dark) = look
                val context = LocalContext.current
                LaunchedEffect(look) { if (!seeThrough) window.setBackgroundDrawable(ColorDrawable(serviceColors(context, style, dark).page)) }
                AppTheme(style, dark, car = true) {
                    val scheme = MaterialTheme.colorScheme
                    val palette = remember(scheme, style) { if (style == AppStyle.EXPRESSIVE) expressivePalette(scheme) else null }
                    CompositionLocalProvider(LocalExpressivePalette provides palette) { Content(current, catalog) }
                }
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
