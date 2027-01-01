package dev.carplaysender.launcher

import androidx.compose.ui.unit.Dp
import dev.carplaysender.display.WheelColors
import dev.carplaysender.display.OneUiWheelPainter
import dev.carplaysender.display.LetterWheelPainter
import dev.carplaysender.display.ExpressiveWheelPainter
import dev.carplaysender.dashboard.oneui.OneUiLightColors
import dev.carplaysender.dashboard.oneui.OneUiDarkColors
import android.content.Context
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import dev.carplaysender.dashboard.oneui.OneUiGray
import dev.carplaysender.dashboard.style.AppStyle
import dev.carplaysender.dashboard.style.Style
import dev.carplaysender.dashboard.style.expressiveScheme

/** Colours of the car screen that the One UI tokens lack. */
@Immutable
internal class CarPalette(
    /** One flat colour, because several windows have to look like one page. */
    val Page: Color,
    /** The floating bars at the side and the bottom. */
    val Sidebar: Brush,
    val Charging: Color,
    val Card: Color,
    val MapCard: Color,
    val Shortcuts: Color,
    /** Behind the launcher's own symbols. */
    val Tile: Color,
    val LastDrawerDot: Color,
    val Disc: Color,
    val DiscRing: Color,
    /** The thin edge of what lies over something else. */
    val Rim: Color
) {
    /** Makes white text readable on any cover, so it is the same in both. */
    val ArtScrim = Brush.verticalGradient(listOf(Color(0x33000000), Color(0xB3000000)))
}

/** Measured from Samsung Auto. */
private val DarkPalette = CarPalette(
    Page = Color(0xFF0A111D), // same as `car_background`
    Sidebar = Brush.verticalGradient(listOf(Color(0xFF36353F), Color(0xFF2E323D))),
    Charging = Color(0xFF3DDC84),
    Card = Color(0xFF34353B),
    MapCard = Color(0xFF24262A),
    Shortcuts = Color(0xFF424347),
    Tile = OneUiGray.G95,
    LastDrawerDot = Color(0xFFF2F2F5),
    Disc = Color(0xFF45464D),
    DiscRing = Color(0xFF3E3F46),
    Rim = Color(0x24FFFFFF)
)

/** One UI's light grays. */
private val LightPalette = CarPalette(
    Page = OneUiGray.G05,
    Sidebar = SolidColor(OneUiGray.G01),
    Charging = Color(0xFF1FA463),
    Card = OneUiGray.G01,
    MapCard = OneUiGray.G01,
    Shortcuts = OneUiGray.G15,
    Tile = OneUiGray.G15,
    LastDrawerDot = OneUiGray.G60,
    Disc = OneUiGray.G15,
    DiscRing = OneUiGray.G10,
    Rim = Color(0x1A000000)
)

/** Material's palette comes from the wallpaper, so it is made for each window; null in One UI. */
internal val LocalExpressivePalette = staticCompositionLocalOf<CarPalette?> { null }

internal val CarColors: CarPalette
    @Composable @ReadOnlyComposable get() = LocalExpressivePalette.current ?: if (Style.colors.isDark) DarkPalette else LightPalette

/** The same colours for what the Shizuku service draws. */
class ServiceColors(val page: Int, val card: Int, val wheel: WheelColors)

fun serviceColors(context: Context, style: AppStyle, dark: Boolean): ServiceColors {
    if (style == AppStyle.EXPRESSIVE) {
        val scheme = expressiveScheme(context, dark)
        val palette = expressivePalette(scheme)
        val wheel = wheelColors(
            scheme.surfaceContainerHigh, scheme.primaryContainer, scheme.onPrimaryContainer, scheme.onSurface,
            scheme.primary, scheme.onPrimary, scheme.tertiaryContainer, scheme.onTertiaryContainer
        )
        return ServiceColors(palette.Page.toArgb(), palette.Card.toArgb(), wheel)
    }
    val palette = if (dark) DarkPalette else LightPalette
    val tokens = if (dark) OneUiDarkColors else OneUiLightColors
    val wheel = wheelColors(
        palette.Card, palette.Shortcuts, tokens.onSurface, tokens.onSurface, tokens.accent, Color.White, palette.Card, tokens.onSurface
    )
    return ServiceColors(palette.Page.toArgb(), palette.Card.toArgb(), wheel)
}

private fun wheelColors(panel: Color, disc: Color, onDisc: Color, text: Color, accent: Color, onAccent: Color, special: Color, onSpecial: Color) = WheelColors(
    panel.toArgb(), disc.toArgb(), onDisc.toArgb(), text.toArgb(), accent.toArgb(), onAccent.toArgb(), special.toArgb(), onSpecial.toArgb()
)

/** Letters for the knob, drawn the way of [style]. */
fun letterWheelPainter(style: AppStyle, colors: ServiceColors, width: Int, height: Int, densityDpi: Int): LetterWheelPainter {
    fun pixels(dp: Dp) = dp.value * densityDpi / 160
    return if (style == AppStyle.EXPRESSIVE) ExpressiveWheelPainter(width, height, pixels(36.dp), colors.wheel)
    else OneUiWheelPainter(width, height, pixels(CarDimens.AppRadius), colors.wheel)
}

/** When the car screen is light. [AUTO] does what the car asks for, or is like the phone if the car says nothing. */
enum class CarLook {
    AUTO, LIGHT, DARK;

    fun isDark(carNight: Boolean?, phoneNight: Boolean): Boolean = when (this) {
        AUTO -> carNight ?: phoneNight
        LIGHT -> false
        DARK -> true
    }
}

/** Distances that several windows share, so that together they look like one page. */
object CarDimens {
    /** Around the sidebar and the cards, and between them. */
    val Margin = 14.dp
    val Radius = 22.dp
    /** Of apps, like One UI's pop-up windows and cards. */
    val AppRadius = 26.dp
    /** Around the assistant, which lies over the apps. Wide enough to hide its square corners. */
    val AssistantFrame = 8.dp
    /** The bar itself is this less the gap above and the margin below, which ends level with the sidebar. */
    val Taskbar = 68.dp
    val TaskbarGap = 6.dp
    internal val Panel = RoundedCornerShape(Radius)
    internal val ExpressivePanel = RoundedCornerShape(32.dp)
}
