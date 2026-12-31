package dev.carplaysender.app

import dev.carplaysender.protocol.api.ProtocolLogEntry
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
}
