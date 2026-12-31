package dev.carplaysender.launcher

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** Colours of the car screen, which is always dark. The rest comes from the One UI tokens. */
internal object CarColors {
    val SidebarTop = Color(0xFF262C3A)
    val SidebarBottom = Color(0xFF30323E)
    val Charging = Color(0xFF3DDC84)
    val Page = Brush.verticalGradient(listOf(Color(0xFF1B2130), Color(0xFF0D1220)))
    val Card = Color(0xFF2B303D)
    val MapCard = Brush.linearGradient(listOf(Color(0xFF5B7BE0), Color(0xFF6A5BD0), Color(0xFF7FA4D8)))
    val Shortcuts = Color(0xE64A4C55)
    val ArtScrim = Brush.verticalGradient(listOf(Color(0x33000000), Color(0xB3000000)))
}
