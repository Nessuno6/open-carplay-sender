package dev.carplaysender.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AssistScreenshotTest {
    private val setting = "secure assist_screenshot_enabled"
    private val note = "global carplaysender_restore_assist_screenshot"
    private val stored = mutableMapOf<String, String>()

    private fun settings(arguments: List<String>): String? {
        val key = "${arguments[1]} ${arguments[2]}"
        return when (arguments[0]) {
            "put" -> "".also { stored[key] = arguments[3] }
            "delete" -> "".also { stored.remove(key) }
            else -> stored[key] ?: "null"
        }
    }

    private val screenshot = AssistScreenshot(::settings)

    @Test
    fun `the setting is off only meanwhile`() {
        for (before in listOf("1", null)) {
            stored.clear()
            before?.let { stored[setting] = it }
            assertEquals("0", screenshot.without { stored[setting] })
            assertEquals("as it was, set or not", before?.let { mapOf(setting to it) }.orEmpty(), stored)
        }
    }

    @Test
    fun `it leaves the setting alone if Android does not say what it is`() {
        val commands = mutableListOf<String>()
        AssistScreenshot { commands += it[0]; null }.without { }
        assertEquals(listOf("get"), commands)
    }

    @Test
    fun `the next start also repairs one that was never chosen`() {
        stored[setting] = "0"
        stored[note] = "unset"
        screenshot.recover()
        assertEquals(emptyMap<String, String>(), stored)
    }

    @Test
    fun `it is on again after a failure`() {
        stored[setting] = "1"
        assertThrows(IllegalStateException::class.java) { screenshot.without { error("no assistant") } }
        assertEquals(mapOf(setting to "1"), stored)
    }

    @Test
    fun `it stays off if the user turned it off`() {
        stored[setting] = "0"
        screenshot.without { }
        screenshot.recover()
        assertEquals(mapOf(setting to "0"), stored)
    }

    @Test
    fun `the next start repairs it after a crash`() {
        stored[setting] = "0"
        stored[note] = "1"
        screenshot.recover()
        assertEquals(mapOf(setting to "1"), stored)
    }
}
