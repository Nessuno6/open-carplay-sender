package dev.carplaysender.app

import android.content.Context
import android.os.Build
import dev.carplaysender.protocol.api.ProtocolLogEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Persists protocol log entries and uncaught crash traces under [Context.getFilesDir]/logs
 * so diagnostic logs survive app restarts and crashes and can be shared from Settings.
 */
class DiagnosticLogStore(context: Context) {
    private val logsDir = File(context.filesDir, "logs").apply { mkdirs() }
    private val sessionFile = File(logsDir, "session.log")
    private val crashFile = File(logsDir, "last_crash.log")
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "DiagnosticLogWriter").apply { isDaemon = true } }
    private val lock = Any()

    private val _lastCrashSummary = MutableStateFlow(readCrashSummary())
    val lastCrashSummary: StateFlow<String?> = _lastCrashSummary.asStateFlow()

    /** Installs a global uncaught exception handler that flushes crash details to disk synchronously. */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { recordCrashSync(thread.name, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Records an app launch marker in the persistent session log. */
    fun recordAppStart() {
        val header = "=== App start v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · " +
            "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${fullTimestamp()} ==="
        appendLineAsync(header)
    }

    /** Appends a single protocol log entry to disk asynchronously. */
    fun appendEntry(entry: ProtocolLogEntry) {
        appendLineAsync(formatEntryLine(entry))
    }

    /** Synchronously writes crash stack trace + recent session log tail to [crashFile]. */
    fun recordCrashSync(threadName: String, throwable: Throwable) {
        val stack = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }.toString()
        val tail = synchronized(lock) {
            if (sessionFile.exists()) {
                sessionFile.readLines().takeLast(CRASH_LOG_TAIL_LINES).joinToString("\n")
            } else {
                ""
            }
        }
        val report = buildString {
            appendLine("=== CRASH ${fullTimestamp()} ===")
            appendLine("App: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: $threadName")
            appendLine()
            appendLine(stack.trimEnd())
            if (tail.isNotBlank()) {
                appendLine()
                appendLine("=== Recent protocol log before crash ===")
                appendLine(tail)
            }
        }
        synchronized(lock) {
            logsDir.mkdirs()
            crashFile.writeText(report)
            appendRawLocked("${shortTimestamp()} CRASH info ${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}")
        }
        _lastCrashSummary.value = "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}".trim()
    }

    /** Loads the most recent saved log lines as [ProtocolLogEntry] items for display after restart/crash. */
    fun loadRecentEntries(maxLines: Int = 120): List<ProtocolLogEntry> {
        val lines = synchronized(lock) {
            if (!sessionFile.exists()) emptyList() else sessionFile.readLines().takeLast(maxLines)
        }
        val now = System.currentTimeMillis()
        val restored = lines.mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            ProtocolLogEntry(
                timestampMs = now,
                layer = if (trimmed.contains("CRASH")) "CRASH" else "SAVED",
                direction = ProtocolLogEntry.Direction.INTERNAL,
                summary = trimmed
            )
        }.toMutableList()
        readCrashSummary()?.let { summary ->
            restored += ProtocolLogEntry(
                timestampMs = now,
                layer = "CRASH",
                direction = ProtocolLogEntry.Direction.INTERNAL,
                summary = "Previous crash saved: $summary (tap Share diagnostic logs to export full trace)"
            )
        }
        return restored
    }

    /** Builds the full diagnostic bundle text (last crash + saved session log). */
    fun buildFullReportText(liveEntries: List<ProtocolLogEntry> = emptyList()): String = synchronized(lock) {
        buildString {
            appendLine("Open CarPlay Sender Diagnostic Log")
            appendLine("Version: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Exported: ${fullTimestamp()}")
            if (crashFile.exists()) {
                appendLine()
                appendLine(crashFile.readText().trimEnd())
            }
            appendLine()
            appendLine("=== Saved session log ===")
            if (sessionFile.exists()) {
                appendLine(sessionFile.readText().trimEnd())
            } else if (liveEntries.isNotEmpty()) {
                liveEntries.forEach { appendLine(formatEntryLine(it)) }
            } else {
                appendLine("(empty)")
            }
        }
    }

    /** Writes a shareable .txt bundle under [logsDir] and returns the file. */
    fun exportShareFile(liveEntries: List<ProtocolLogEntry> = emptyList()): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(logsDir, "carplay-sender-logs-$stamp.txt")
        // Clean up older export files so only the latest export stays around.
        logsDir.listFiles { f -> f.name.startsWith("carplay-sender-logs-") && f.name.endsWith(".txt") }
            ?.forEach { runCatching { it.delete() } }
        out.writeText(buildFullReportText(liveEntries))
        return out
    }

    /** Clears persisted session and crash logs. */
    fun clear() {
        synchronized(lock) {
            runCatching { sessionFile.delete() }
            runCatching { crashFile.delete() }
            logsDir.listFiles { f -> f.name.startsWith("carplay-sender-logs-") }
                ?.forEach { runCatching { it.delete() } }
        }
        _lastCrashSummary.value = null
    }

    private fun readCrashSummary(): String? = synchronized(lock) {
        if (!crashFile.exists()) return null
        val lines = crashFile.readLines()
        val exceptionLine = lines.firstOrNull { line ->
            line.contains("Exception") || line.contains("Error")
        }
        exceptionLine?.take(160) ?: lines.firstOrNull()?.take(160)
    }

    private fun appendLineAsync(line: String) {
        writer.execute {
            runCatching {
                synchronized(lock) { appendRawLocked(line) }
            }
        }
    }

    private fun appendRawLocked(line: String) {
        logsDir.mkdirs()
        sessionFile.appendText(line + "\n")
        if (sessionFile.length() > MAX_SESSION_BYTES) {
            val kept = sessionFile.readLines().takeLast(TRIM_KEEP_LINES).joinToString("\n") + "\n"
            sessionFile.writeText(kept)
        }
    }

    private fun formatEntryLine(entry: ProtocolLogEntry): String {
        val dir = when (entry.direction) {
            ProtocolLogEntry.Direction.TX -> "sent"
            ProtocolLogEntry.Direction.RX -> "received"
            ProtocolLogEntry.Direction.INTERNAL -> "info"
        }
        return "${shortTimestamp(entry.timestampMs)} ${entry.layer} $dir ${entry.summary}"
    }

    private fun shortTimestamp(ms: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(ms))

    private fun fullTimestamp(ms: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(ms))

    private companion object {
        const val MAX_SESSION_BYTES = 256 * 1024L
        const val TRIM_KEEP_LINES = 1_200
        const val CRASH_LOG_TAIL_LINES = 120
    }
}
