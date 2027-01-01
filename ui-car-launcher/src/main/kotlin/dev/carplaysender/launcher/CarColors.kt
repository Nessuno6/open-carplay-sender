package dev.carplaysender.launcher

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp

/** Colours of the car screen, which is always dark, measured from Samsung Auto. The rest comes from the One UI tokens. */
internal object CarColors {
    /** One flat colour, because several windows have to look like one page. Same as `car_background`. */
    val Page = Color(0xFF0A111D)
    val Sidebar = Brush.verticalGradient(listOf(Color(0xFF36353F), Color(0xFF2E323D)))
    val Taskbar = Color(0xFF05080F)
    val Charging = Color(0xFF3DDC84)
    val Card = Color(0xFF34353B)
    val MapCard = Color(0xFF24262A)
    val Shortcuts = Color(0xFF424347)
    val Disc = Color(0xFF45464D)
    val DiscRing = Color(0xFF3E3F46)
    val ArtScrim = Brush.verticalGradient(listOf(Color(0x33000000), Color(0xB3000000)))
}

/** The same colours for what the Shizuku service draws. */
val CAR_PAGE_COLOR: Int = CarColors.Page.toArgb()
val CAR_CARD_COLOR: Int = CarColors.Card.toArgb()

/** Distances that several windows share, so that together they look like one page. */
object CarDimens {
    /** Around the sidebar and the cards, and between them. */
    val Margin = 14.dp
    val Radius = 22.dp
    /** Of apps, like One UI's pop-up windows and cards. */
    val AppRadius = 26.dp
    /** Around the assistant, which lies over the apps. Wide enough to hide its square corners. */
    val AssistantFrame = 8.dp
    /** The edge above the live map that gives its card round corners; as high as they need. */
    val MapTop = Radius
    /** The bar below the live map, with the shortcuts. */
    val MapBar = 66.dp
    val Taskbar = 52.dp
    internal val Panel = RoundedCornerShape(Radius)
}
