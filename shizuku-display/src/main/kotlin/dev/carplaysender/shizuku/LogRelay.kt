package dev.carplaysender.shizuku

/**
 * Passes log lines to one sink in order. Lines that arrive while there is no sink wait for the next
 * one, the oldest being dropped first. A line that repeats the previous one is counted instead of
 * sent, so a failure on every touch event cannot push everything else out of the log.
 */
internal class LogRelay(private val now: () -> Long = System::currentTimeMillis) {
    private class Line(val timeMs: Long, val text: String)

    private val waiting = ArrayDeque<Line>()
    private var sink: ((Long, String) -> Unit)? = null
    private var last: String? = null
    private var lastSentMs = 0L
    private var repeats = 0

    @Synchronized
    fun attach(newSink: ((Long, String) -> Unit)?) {
        sink = newSink
        flush()
    }

    @Synchronized
    fun add(text: String) {
        val time = now()
        if (text == last && time - lastSentMs < REPEAT_WINDOW_MS) {
            repeats++
            return
        }
        if (repeats > 0) enqueue(Line(time, "(previous line repeated $repeats more times)"))
        repeats = 0
        last = text
        lastSentMs = time
        enqueue(Line(time, text))
        flush()
    }

    private fun enqueue(line: Line) {
        if (waiting.size == MAX_WAITING) waiting.removeFirst()
        waiting.addLast(line)
    }

    private fun flush() {
        val target = sink ?: return
        while (waiting.isNotEmpty()) {
            val line = waiting.first()
            try {
                target(line.timeMs, line.text)
            } catch (_: Exception) { // the app is gone; keep the lines for when it returns
                sink = null
                return
            }
            waiting.removeFirst()
        }
    }

    companion object {
        const val MAX_WAITING = 200
        const val REPEAT_WINDOW_MS = 10_000L
    }
}
