package dev.carplaysender.app

import dev.carplaysender.protocol.api.ProtocolLogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DiagnosticLogStoreTest {

    @Test
    fun persistsCrashAndSessionLogsAcrossRestarts() {
        val context = RuntimeEnvironment.getApplication()
        val store = DiagnosticLogStore(context)
        store.clear()
        assertNull(store.lastCrashSummary.value)

        store.recordCrashSync("DefaultDispatcher-worker-1", IllegalStateException("Simulated Wi-Fi crash"))

        val reloaded = DiagnosticLogStore(context)
        assertNotNull(reloaded.lastCrashSummary.value)
        assertTrue(reloaded.lastCrashSummary.value!!.contains("IllegalStateException"))

        val report = reloaded.buildFullReportText(
            listOf(ProtocolLogEntry(1_000L, "WIFI", ProtocolLogEntry.Direction.INTERNAL, "Joined MINI03304 CarPlay"))
        )
        assertTrue(report.contains("Simulated Wi-Fi crash"))
        assertTrue(report.contains("DefaultDispatcher-worker-1"))

        val exported = reloaded.exportShareFile()
        assertTrue(exported.exists())
        assertTrue(exported.readText().contains("Simulated Wi-Fi crash"))

        val entries = reloaded.loadRecentEntries()
        assertTrue(entries.any { it.layer == "CRASH" })

        reloaded.clear()
        assertNull(DiagnosticLogStore(context).lastCrashSummary.value)
    }

    @Test
    fun savesNothingWhileSavingIsOff() {
        val context = RuntimeEnvironment.getApplication()
        val store = DiagnosticLogStore(context)
        store.clear()
        assertTrue(store.savingEnabled.value)
        store.appendEntry(ProtocolLogEntry(1_000L, "WIFI", ProtocolLogEntry.Direction.INTERNAL, "kept line"))
        assertTrue(store.buildFullReportText().contains("kept line"))

        store.setSavingEnabled(false)
        val live = ProtocolLogEntry(2_000L, "WIFI", ProtocolLogEntry.Direction.INTERNAL, "live line")
        store.appendEntry(live)
        store.recordCrashSync("main", IllegalStateException("unsaved crash"))

        val reloaded = DiagnosticLogStore(context)
        assertFalse(reloaded.savingEnabled.value)
        assertNull(reloaded.lastCrashSummary.value)
        // What was saved before stays; nothing new was added.
        val saved = reloaded.buildFullReportText()
        assertTrue(saved.contains("kept line"))
        assertFalse(saved.contains("live line"))
        assertFalse(saved.contains("unsaved crash"))
        // A report still carries what happened since the app opened.
        assertTrue(reloaded.buildFullReportText(listOf(live)).contains("live line"))

        reloaded.setSavingEnabled(true)
        reloaded.appendEntry(live)
        assertTrue(reloaded.buildFullReportText().contains("live line"))
        reloaded.clear()
    }

    @Test
    fun reportIsRedactedAndCarriesDetails() {
        val store = DiagnosticLogStore(RuntimeEnvironment.getApplication())
        store.clear()
        store.appendEntry(ProtocolLogEntry(1_000L, "BT", ProtocolLogEntry.Direction.INTERNAL, "Saved Anna's Mini AA:BB:CC:DD:EE:FF"))
        val report = store.buildFullReportText(details = listOf("Shizuku: Ready"), knownNames = listOf("Anna's Mini"))
        assertTrue(report.contains("Shizuku: Ready"))
        assertTrue(report.contains("Saved <NAME-1> <MAC-1>"))
        assertFalse(report.contains("Anna"))
        store.clear()
    }

    @Test
    fun issueUrlPrefillsTheForm() {
        val url = ProblemReport.issueUrl("owner/repo", "1.0 (2)", "Samsung SM-S928B", "15 (API 35)")
        assertEquals("/owner/repo/issues/new", url.path)
        assertEquals("bug_report.yml", url.getQueryParameter("template"))
        assertEquals("1.0 (2)", url.getQueryParameter("app_version"))
        assertEquals("Samsung SM-S928B", url.getQueryParameter("phone"))
        assertEquals("15 (API 35)", url.getQueryParameter("android_version"))
    }
}
