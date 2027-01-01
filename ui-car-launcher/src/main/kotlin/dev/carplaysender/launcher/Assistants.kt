package dev.carplaysender.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

/** The light on the car screen while an assistant listens, after the one it draws on the phone. */
enum class AssistantLight { AROUND, FROM_BELOW }

data class Assistant(
    val packageName: String,
    val label: String,
    /** The activity that listens, and what it has to be asked. Empty for the phone's own assistant, which the system starts. */
    val className: String = "",
    val action: String = "",
    val light: AssistantLight = AssistantLight.AROUND,
    /** Who uses the microphone for it. */
    val listener: String = packageName
)

/**
 * The assistants that listen right away and leave the apps in view. Others can be asked to, too, but
 * Claude then opens its whole app and Alexa a page of its own, which is not for driving.
 */
object Assistants {
    private const val GOOGLE = "com.google.android.googlequicksearchbox"
    private const val GEMINI = "com.google.android.apps.bard"
    private const val BIXBY = "com.samsung.android.bixby.agent"
    /** Records for Bixby, also when it was started by a button. */
    private const val BIXBY_LISTENER = "com.samsung.android.bixby.wakeup"

    /** What each has to be asked when it is not the phone's own. Google's answer to a headset's button needs a headset. */
    private val ACTIONS = mapOf(GOOGLE to "android.intent.action.VOICE_ASSIST", BIXBY to Intent.ACTION_VOICE_COMMAND)

    /** The phone's own assistant first. */
    fun installed(context: Context): List<Assistant> {
        val packages = context.packageManager
        val own = ownAssistant(context)
        return (listOf(own) + ACTIONS.keys).distinct().mapNotNull { name ->
            // Google's assistant is Gemini, which has its name and icon in an app of its own.
            val label = (if (name == GOOGLE) label(packages, GEMINI) else null) ?: label(packages, name) ?: return@mapNotNull null
            val light = if (name == BIXBY) AssistantLight.FROM_BELOW else AssistantLight.AROUND
            val listener = if (name == BIXBY && label(packages, BIXBY_LISTENER) != null) BIXBY_LISTENER else name
            if (name == own) return@mapNotNull Assistant(name, label, light = light, listener = listener)
            val action = ACTIONS.getValue(name)
            val activity = packages.queryIntentActivities(Intent(action).setPackage(name), 0).map { it.activityInfo }.firstOrNull { it.exported }
            activity?.let { Assistant(name, label, it.name, action, light, listener) }
        }
    }

    /** The one the user picked, else the phone's own. */
    fun choose(installed: List<Assistant>, picked: String?): Assistant? = installed.firstOrNull { it.packageName == picked } ?: installed.firstOrNull()

    private fun ownAssistant(context: Context): String = try {
        Settings.Secure.getString(context.contentResolver, "assistant")?.let(ComponentName::unflattenFromString)?.packageName
    } catch (e: SecurityException) {
        null
    } ?: GOOGLE

    private fun label(packages: PackageManager, name: String): String? = try {
        packages.getApplicationLabel(packages.getApplicationInfo(name, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }
}
