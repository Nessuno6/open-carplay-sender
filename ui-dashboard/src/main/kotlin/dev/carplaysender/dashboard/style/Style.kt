package dev.carplaysender.dashboard.style

import androidx.compose.animation.core.spring
import android.content.Context
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.LocalOneUiColors
import dev.carplaysender.dashboard.oneui.LocalOneUiType
import dev.carplaysender.dashboard.oneui.OneUi
import dev.carplaysender.dashboard.oneui.OneUiColors
import dev.carplaysender.dashboard.oneui.OneUiShapes
import dev.carplaysender.dashboard.oneui.OneUiTheme
import dev.carplaysender.dashboard.oneui.OneUiType

/** How the whole interface looks: like Samsung's apps, or Google's Material 3 Expressive. */
enum class AppStyle {
    ONE_UI, EXPRESSIVE;

    companion object {
        /** What fits the phone, until the user chooses. */
        val default: AppStyle get() = if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) ONE_UI else EXPRESSIVE
    }
}

private val LocalAppStyle = staticCompositionLocalOf { AppStyle.ONE_UI }

@Immutable
class StyleShapes(val card: Shape, val tile: Shape, val capsule: Shape)

private val OneUiStyleShapes = StyleShapes(OneUiShapes.Card, OneUiShapes.TileSmall, OneUiShapes.Capsule)
private val ExpressiveShapes = StyleShapes(RoundedCornerShape(28.dp), RoundedCornerShape(20.dp), CircleShape)

/** The tokens of the style in use. Both styles fill the same roles, so screens need not ask which one it is. */
object Style {
    val current: AppStyle @Composable @ReadOnlyComposable get() = LocalAppStyle.current
    val expressive: Boolean @Composable @ReadOnlyComposable get() = LocalAppStyle.current == AppStyle.EXPRESSIVE
    val colors: OneUiColors @Composable @ReadOnlyComposable get() = OneUi.colors
    val type: OneUiType @Composable @ReadOnlyComposable get() = OneUi.type
    val shapes: StyleShapes @Composable @ReadOnlyComposable get() = if (expressive) ExpressiveShapes else OneUiStyleShapes
    /** Text and symbols on [OneUiColors.accent]. Material's accent is light in the dark look, so white would not be readable. */
    val onAccent: Color @Composable @ReadOnlyComposable get() = if (expressive) MaterialTheme.colorScheme.onPrimary else Color.White
}

/** @param car the picture goes to a car, see [CarMotion] */
@Composable
fun AppTheme(style: AppStyle, dark: Boolean, car: Boolean = false, content: @Composable () -> Unit) {
    if (style == AppStyle.ONE_UI) {
        OneUiTheme(darkTheme = dark) { CompositionLocalProvider(LocalAppStyle provides style, content = content) }
        return
    }
    MaterialExpressiveTheme(colorScheme = expressiveScheme(LocalContext.current, dark), motionScheme = if (car) CarMotion else MotionScheme.expressive(), typography = Typography()) {
        CompositionLocalProvider(
            LocalAppStyle provides style,
            LocalOneUiColors provides MaterialTheme.colorScheme.asTokens(dark),
            LocalOneUiType provides MaterialTheme.typography.asTokens(),
            content = content
        )
    }
}

/**
 * Material's springs for a car, which shows at most 30 pictures a second. The phone's fast ones are over
 * after three or four of those and their bounce looks like a stutter, so these take longer and hardly bounce.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private object CarMotion : MotionScheme {
    override fun <T> defaultSpatialSpec() = spring<T>(.85f, 220f)
    override fun <T> fastSpatialSpec() = spring<T>(.85f, 350f)
    override fun <T> slowSpatialSpec() = spring<T>(.9f, 140f)
    override fun <T> defaultEffectsSpec() = spring<T>(1f, 300f)
    override fun <T> fastEffectsSpec() = spring<T>(1f, 500f)
    override fun <T> slowEffectsSpec() = spring<T>(1f, 200f)
}

/** Material's colours from the user's wallpaper. */
fun expressiveScheme(context: Context, dark: Boolean): ColorScheme =
    if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

private fun ColorScheme.asTokens(dark: Boolean) = OneUiColors(
    isDark = dark,
    background = surfaceContainer, surface = surfaceBright, surfaceContainer = secondaryContainer, surfaceContainerHigh = surfaceContainerHighest,
    onSurface = onSurface, onSurfaceVariant = onSurfaceVariant, onSurfaceTertiary = outline,
    divider = outlineVariant, glass = surfaceContainerHigh, glassTint = Color.Transparent, glassRim = Color.Transparent,
    pressed = onSurface.copy(alpha = .1f), selectedCapsule = primaryContainer, scrim = scrim.copy(alpha = .32f), searchPill = surfaceContainerHigh,
    toast = inverseSurface, onToast = inverseOnSurface,
    accent = primary, positive = tertiary, negative = error, warning = error
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun Typography.asTokens() = OneUiType(
    hero = headlineLargeEmphasized, heroSubtitle = bodyMedium, toolbarTitle = titleLargeEmphasized, subpageTitle = titleLargeEmphasized,
    sectionHeader = titleMediumEmphasized, sectionLabel = titleSmallEmphasized, listPrimary = titleMedium, listSecondary = bodyMedium,
    body = bodyLarge, button = labelLargeEmphasized, chip = labelLarge, navLabel = labelMedium, caption = labelMedium,
    displayLight = displayMedium, displayBold = displayMediumEmphasized
)
