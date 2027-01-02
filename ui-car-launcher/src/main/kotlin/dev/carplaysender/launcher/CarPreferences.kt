package dev.carplaysender.launcher

import android.content.Context
import android.content.SharedPreferences
import dev.carplaysender.dashboard.style.AppStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What opens for a text field on the car screen. */
enum class CarKeyboard(val label: String, val about: String) {
    ON_SCREEN("Normal", "Your keyboard, on the car screen"),
    WHEEL("Rotating", "Letters in a circle on the car screen. Turn the car's knob, or tap them"),
    ON_PHONE("On the phone", "Your keyboard, on the phone. Only to be used by the passenger, never while driving")
}

data class CarSettings(
    val mapApp: String? = null,
    val musicApp: String? = null,
    val hiddenApps: Set<String> = emptySet(),
    /** 160 to 240: how large content is, see ShizukuDisplaySource.densityFor. */
    val baseDpi: Int = 200,
    /** Show the taskbar below the apps. Applied when the display starts. */
    val taskbar: Boolean = true,
    /** Show the greeting, date and optional weather card above music on Home. */
    val greetingCard: Boolean = true,
    /** Show new messages. Off until the user wants it, because it needs access to all notifications. */
    val messages: Boolean = false,
    val groupMessages: Boolean = true,
    /** Show the first line of a message, which passengers can read too. */
    val messagePreview: Boolean = false,
    val replies: List<String> = CarPreferences.DEFAULT_REPLIES,
    /** Apps to open together, offered in the taskbar and among all apps. */
    val combos: List<Combo> = Combo.DEFAULTS,
    /** Package of the assistant to talk to; null for the phone's own. */
    val assistant: String? = null,
    /** The assistant floats over the apps and does not see the phone's screen; otherwise it opens in a card. */
    val assistantOverApps: Boolean = true,
    /** The assistant hears you through the car's microphone; otherwise through the phone's. */
    val assistantHearsCar: Boolean = true,
    /** Play the sounds of notifications in the car. Otherwise they are silent while it is connected. */
    val notificationSounds: Boolean = false,
    /** Carry normal phone calls over CarPlay, unless they are on Bluetooth. New, so the user has to ask for it. */
    val phoneCalls: Boolean = false,
    val keyboard: CarKeyboard = CarKeyboard.ON_SCREEN,
    /** The sky behind the greeting. Off until the user wants it, because it needs the phone's position. */
    val weather: Boolean = false,
    val look: CarLook = CarLook.AUTO,
    /** Of the car screen and the phone app. */
    val style: AppStyle = AppStyle.default
)

/** Whose microphone the assistant gets, by [CarSettings.assistantHearsCar]. */
val MICROPHONE_CHOICES = listOf(true to "The car's", false to "The phone's")
const val MICROPHONE_HINT = "Choose the phone's if the assistant does not hear you in your car"

const val NOTIFICATION_SOUNDS = "Notification sounds"
const val NOTIFICATION_SOUNDS_HINT = "Without this, notifications make no sound while your car is connected, and the music stays as loud as it is"

const val PHONE_CALLS = "Phone calls over CarPlay"
const val PHONE_CALLS_HINT = "Normal calls use the car's speakers and microphone, and the car shows who calls. For that, the app may see, answer and end your calls while this is on. Calls on Bluetooth stay there, and emergency calls stay on the phone"

val STYLE_CHOICES = listOf(AppStyle.ONE_UI to "One UI", AppStyle.EXPRESSIVE to "M3 Expressive")

/** The launcher's settings; one instance per process so every window sees changes at once. */
class CarPreferences private constructor(private val prefs: SharedPreferences) {
    private val _settings = MutableStateFlow(
        CarSettings(
            mapApp = prefs.getString("map", null),
            musicApp = prefs.getString("music", null),
            hiddenApps = prefs.getStringSet("hidden", null).orEmpty().toSet(),
            baseDpi = prefs.getInt("dpi", 200),
            taskbar = prefs.getBoolean("taskbar", true),
            greetingCard = prefs.getBoolean("greeting_card", true),
            messages = prefs.getBoolean("messages", false),
            groupMessages = prefs.getBoolean("group_messages", true),
            messagePreview = prefs.getBoolean("message_preview", false),
            replies = prefs.getString("replies", null)?.lines()?.filter { it.isNotEmpty() } ?: DEFAULT_REPLIES,
            combos = prefs.getString("combos", null)?.lines()?.mapNotNull(Combo::decode) ?: Combo.DEFAULTS,
            assistant = prefs.getString("assistant", null),
            assistantOverApps = prefs.getBoolean("assistant_over_apps", true),
            assistantHearsCar = prefs.getBoolean("assistant_hears_car", true),
            notificationSounds = prefs.getBoolean("notification_sounds", false),
            phoneCalls = prefs.getBoolean("phone_calls", false),
            keyboard = CarKeyboard.entries.firstOrNull { it.name == prefs.getString("keyboard", null) } ?: CarKeyboard.ON_SCREEN,
            weather = prefs.getBoolean("weather", false),
            look = CarLook.entries.firstOrNull { it.name == prefs.getString("look", null) } ?: CarLook.AUTO,
            style = AppStyle.entries.firstOrNull { it.name == prefs.getString("style", null) } ?: AppStyle.default
        )
    )
    val settings: StateFlow<CarSettings> = _settings.asStateFlow()

    fun update(change: (CarSettings) -> CarSettings) {
        val next = change(_settings.value)
        _settings.value = next
        prefs.edit().putString("map", next.mapApp).putString("music", next.musicApp)
            .putStringSet("hidden", next.hiddenApps).putInt("dpi", next.baseDpi).putBoolean("taskbar", next.taskbar).putBoolean("greeting_card", next.greetingCard)
            .putBoolean("messages", next.messages).putBoolean("group_messages", next.groupMessages)
            .putBoolean("message_preview", next.messagePreview).putString("replies", next.replies.joinToString("\n"))
            .putString("combos", next.combos.joinToString("\n") { it.encode() }).putBoolean("assistant_over_apps", next.assistantOverApps)
            .putBoolean("assistant_hears_car", next.assistantHearsCar).putBoolean("notification_sounds", next.notificationSounds).putBoolean("phone_calls", next.phoneCalls)
            .putString("assistant", next.assistant).putString("keyboard", next.keyboard.name).putBoolean("weather", next.weather).putString("look", next.look.name).putString("style", next.style.name).apply()
    }

    companion object {
        val DEFAULT_REPLIES = listOf("OK", "On my way", "I'm driving, I'll reply later")
        const val MOST_REPLIES = 5

        @Volatile private var instance: CarPreferences? = null

        fun get(context: Context): CarPreferences = instance ?: synchronized(this) {
            instance ?: CarPreferences(context.applicationContext.getSharedPreferences("car_launcher", Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}
