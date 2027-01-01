package dev.carplaysender.shizuku

import java.util.concurrent.TimeUnit

/**
 * Android's setting "Use screenshot" for the digital assistant, which this turns off for a moment.
 * A note in the global settings survives a crash in that moment, so that the next start can turn
 * the user's setting on again.
 */
internal class AssistScreenshot(private val settings: (List<String>) -> String? = ::runSettings) {
    /** Runs [block] with the setting off. It is only touched if the user has it on, which is Android's default. */
    fun <T> without(block: () -> T): T {
        if (settings(listOf("get", "secure", SETTING)) == "0") return block()
        settings(listOf("put", "global", NOTE, "1"))
        try {
            settings(listOf("put", "secure", SETTING, "0"))
            return block()
        } finally {
            restore()
        }
    }

    fun recover() {
        if (settings(listOf("get", "global", NOTE)) == "1") restore()
    }

    private fun restore() {
        settings(listOf("put", "secure", SETTING, "1"))
        // Last, and only if that worked; otherwise the next start tries again.
        if (settings(listOf("get", "secure", SETTING)) == "1") settings(listOf("delete", "global", NOTE))
        else ServiceLog.w("AssistScreenshot", "Could not turn the assistant's screenshot setting on again")
    }

    private companion object {
        const val SETTING = "assist_screenshot_enabled"
        const val NOTE = "carplaysender_restore_assist_screenshot"
    }
}

/** Android's own settings command, which the shell may use. Null if it fails. */
private fun runSettings(arguments: List<String>): String? = try {
    val process = ProcessBuilder(listOf("cmd", "settings") + arguments).redirectErrorStream(true).start()
    val answer = process.inputStream.bufferedReader().use { it.readText() }.trim()
    if (process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0) answer else null
} catch (e: java.io.IOException) {
    ServiceLog.w("AssistScreenshot", "No settings command", e)
    null
}
