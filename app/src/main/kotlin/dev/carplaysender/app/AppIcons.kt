package dev.carplaysender.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.RecoilKind
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.pressable

/** The app's icons on the home screen. Each is an activity-alias in the manifest, and exactly one is on. */
internal enum class AppIcons(val label: String, private val alias: String, @param:ColorRes val background: Int, @param:DrawableRes val foreground: Int) {
    ONE_UI_LIGHT("One UI light", ".MainActivity", R.color.launcher_oneui_light, R.drawable.ic_launcher_oneui_light_fg),
    ONE_UI_DARK("One UI dark", ".IconOneUiDark", R.color.launcher_oneui_dark, R.drawable.ic_launcher_oneui_dark_fg),
    EXPRESSIVE_LIGHT("M3 light", ".IconExpressiveLight", R.color.launcher_expressive_light, R.drawable.ic_launcher_expressive_light_fg),
    EXPRESSIVE_DARK("M3 dark", ".IconExpressiveDark", R.color.launcher_expressive_dark, R.drawable.ic_launcher_expressive_dark_fg);

    private fun component(context: Context) = ComponentName(context.packageName, "dev.carplaysender.app$alias")

    companion object {
        /** What the user chose, which waits for [apply]. */
        private var wanted: AppIcons? = null

        /** The manifest turns on the first one until the user chooses. */
        private fun active(context: Context): AppIcons = entries.drop(1).firstOrNull {
            context.packageManager.getComponentEnabledSetting(it.component(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } ?: ONE_UI_LIGHT

        fun current(context: Context): AppIcons = wanted ?: active(context)

        fun choose(icon: AppIcons) { wanted = icon }

        /** For when the user has left the app, because Android closes its window when the icon changes. */
        fun apply(context: Context) {
            val icon = wanted ?: return
            wanted = null
            if (icon == active(context)) return
            // The new one first, so that the app is never without an icon.
            for (it in listOf(icon) + (entries - icon)) context.packageManager.setComponentEnabledSetting(
                it.component(context),
                if (it == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }
}

@Composable
internal fun AppIconCard() {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf(AppIcons.current(context)) }
    CardGroup {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("App icon", style = Style.type.listPrimary, color = Style.colors.onSurface)
            Text(
                "Changes when you leave the app. Your home screen may need a moment, or ask you to place it again",
                style = Style.type.listSecondary, color = Style.colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 12.dp)
            )
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (icon in AppIcons.entries) IconChoice(icon, icon == chosen, Modifier.weight(1f)) {
                    if (icon != chosen) {
                        AppIcons.choose(icon)
                        chosen = icon
                    }
                }
            }
        }
    }
}

@Composable
private fun IconChoice(icon: AppIcons, chosen: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.pressable(RecoilKind.Button, RoundedCornerShape(20.dp), role = Role.RadioButton, onClick = onClick)
            .semantics { selected = chosen }.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            Modifier.border(2.dp, if (chosen) Style.colors.accent else Style.colors.divider, RoundedCornerShape(22.dp)).padding(4.dp)
                .size(56.dp).clip(shape).background(colorResource(icon.background)),
            contentAlignment = Alignment.Center
        ) {
            // A launcher shows the middle 72 of an adaptive icon's 108 units.
            Image(painterResource(icon.foreground), null, Modifier.requiredSize(84.dp))
        }
        Text(icon.label, style = Style.type.caption, color = if (chosen) Style.colors.accent else Style.colors.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
