package dev.carplaysender.dashboard.style

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import dev.carplaysender.dashboard.R

/**
 * Every icon of the app, in both styles: One UI's own, and Material Symbols Rounded for Material 3 Expressive.
 * Screens ask for an icon here and never for a drawable, so that the styles cannot mix.
 *
 * @param on Material fills an icon that is selected or switched on; One UI shows that around the icon
 */
enum class AppIcon(@param:DrawableRes private val oneUi: Int, @param:DrawableRes private val material: Int, @param:DrawableRes private val on: Int = material) {
    BACK(R.drawable.oui_fallback_chevron_left, R.drawable.sym_arrow_back),
    UP(R.drawable.oui_fallback_expand_less, R.drawable.sym_keyboard_arrow_up),
    HOME(R.drawable.oui_fallback_home, R.drawable.sym_home, R.drawable.sym_home_fill),
    APPS(R.drawable.oui_fallback_apps, R.drawable.sym_apps),
    HISTORY(R.drawable.oui_fallback_history, R.drawable.sym_history),
    CAR(R.drawable.oui_list_ic_car, R.drawable.sym_directions_car, R.drawable.sym_directions_car_fill),
    SETTINGS(R.drawable.oui_tw_ic_ab_setting_mtrl, R.drawable.sym_settings, R.drawable.sym_settings_fill),
    COPY(R.drawable.oui_fallback_content_copy, R.drawable.sym_content_copy),
    INFO(R.drawable.oui_ic_info, R.drawable.sym_info),
    BLUETOOTH(R.drawable.oui_ic_audio_bluetooth, R.drawable.sym_bluetooth),
    WIFI(R.drawable.oui_quick_panel_icon_wifi, R.drawable.sym_wifi),
    SPLIT(R.drawable.oui_ic_split_view, R.drawable.sym_splitscreen_right, R.drawable.sym_splitscreen_right_fill),
    SWAP(R.drawable.oui_ic_swap_horiz, R.drawable.sym_swap_horiz),
    ASSISTANT(R.drawable.oui_tw_ic_ai_assistant, R.drawable.sym_auto_awesome_fill),
    CALL(R.drawable.oui_ic_stat_sys_phone_call, R.drawable.sym_call_fill),
    MUSIC(R.drawable.oui_ic_audio_media_note_solid, R.drawable.sym_music_note_fill),
    PREVIOUS(R.drawable.oui_fallback_skip_previous, R.drawable.sym_skip_previous_fill),
    PLAY(R.drawable.oui_fallback_play, R.drawable.sym_play_arrow_fill),
    PAUSE(R.drawable.oui_fallback_pause, R.drawable.sym_pause_fill),
    NEXT(R.drawable.oui_fallback_skip_next, R.drawable.sym_skip_next_fill);

    @DrawableRes
    fun id(style: AppStyle, on: Boolean = false): Int = if (style == AppStyle.ONE_UI) oneUi else if (on) this.on else material

    @Composable
    fun painter(on: Boolean = false): Painter = painterResource(id(Style.current, on))
}

/** What One UI draws by hand in the sidebar and the taskbar; these are the Material ones. */
object MaterialGlyphs {
    val back @Composable get() = painterResource(R.drawable.sym_arrow_left_fill)
    val home @Composable get() = painterResource(R.drawable.sym_circle_fill)
    val recents @Composable get() = painterResource(R.drawable.sym_square_fill)

    @Composable
    fun battery(percent: Int, charging: Boolean): Painter = painterResource(
        if (charging) R.drawable.sym_battery_bolt else BATTERY[(percent.coerceIn(0, 100) * (BATTERY.size - 1) + 50) / 100]
    )

    /** @param level 0 to 4 */
    @Composable
    fun signal(level: Int): Painter = painterResource(SIGNAL[level.coerceIn(SIGNAL.indices)])

    private val BATTERY = listOf(
        R.drawable.sym_battery_0, R.drawable.sym_battery_1, R.drawable.sym_battery_2, R.drawable.sym_battery_3,
        R.drawable.sym_battery_4, R.drawable.sym_battery_5, R.drawable.sym_battery_6, R.drawable.sym_battery_full
    )
    private val SIGNAL = listOf(
        R.drawable.sym_signal_0, R.drawable.sym_signal_1, R.drawable.sym_signal_2, R.drawable.sym_signal_3, R.drawable.sym_signal_4
    )
}
