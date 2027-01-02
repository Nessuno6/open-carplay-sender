package dev.carplaysender.shizuku

import java.util.concurrent.TimeUnit

/**
 * Android's setting "Use screenshot" for the digital assistant, which this turns off for a moment.
 * A note in the global settings survives a crash in that moment, so that the next start can turn
 * the user's setting on again.
 */
internal class AssistScreenshot(private val settings: (List<String>) -> String? = ::runSettings) {
    /**
     * Runs [block] with the setting off. It is only touched if the user has it on, or never chose, which
     * Android takes as on and which it is again afterwards.
     */
    fun <T> without(block: () -> T): T {
        val note = when (settings(listOf("get", "secure", SETTING))) {
            "1" -> WAS_ON
            UNSET -> WAS_UNSET
            else -> return block() // off, or Android did not say
        }
        settings(listOf("put", "global", NOTE, note))
        try {
            settings(listOf("put", "secure", SETTING, "0"))
            return block()
        } finally {
            restore(note)
        }
    }

    fun recover() {
        val note = settings(listOf("get", "global", NOTE))
        if (note == WAS_ON || note == WAS_UNSET) restore(note)
    }

    private fun restore(note: String) {
        settings(if (note == WAS_ON) listOf("put", "secure", SETTING, "1") else listOf("delete", "secure", SETTING))
        // Last, and only if that worked; otherwise the next start tries again.
        if (settings(listOf("get", "secure", SETTING)) == (if (note == WAS_ON) "1" else UNSET)) settings(listOf("delete", "global", NOTE))
        else ServiceLog.w("AssistScreenshot", "Could not turn the assistant's screenshot setting on again")
    }

    private companion object {
        const val SETTING = "assist_screenshot_enabled"
        const val NOTE = "carplaysender_restore_assist_screenshot"
        const val WAS_ON = "1"
        const val WAS_UNSET = "unset"
        /** What the command prints for a setting without a value. */
        const val UNSET = "null"
    }
}

/** Android's own settings command, which the shell may use. Null if it fails or hangs. */
private fun runSettings(arguments: List<String>): String? = try {
    val process = ProcessBuilder(listOf("cmd", "settings") + arguments).redirectErrorStream(true).start()
    // Its answer is one short line, so it can end before anyone reads that.
    if (process.waitFor(2, TimeUnit.SECONDS)) {
        process.inputStream.bufferedReader().use { it.readText() }.trim().takeIf { process.exitValue() == 0 }
    } else {
        process.destroyForcibly()
        null
    }
} catch (e: java.io.IOException) {
    ServiceLog.w("AssistScreenshot", "No settings command", e)
    null
}
