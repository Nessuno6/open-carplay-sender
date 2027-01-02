package dev.carplaysender.app

/**
 * Decides when a talk with the assistant is over. Any sound counts as its reply, a notification included,
 * so the talk goes on as long as the assistant still listens, and for a while after that so it can think.
 */
internal class AssistantTurn(private val startMs: Long) {
    private var heardMs: Long? = null
    private var waitUntilMs = startMs + FIRST_WAIT_MS
    private var askAgainMs = startMs

    fun heard(now: Long) {
        heardMs = now
    }

    /**
     * [listening] is asked only when the talk seems over, because that costs a call to another process.
     *
     * @param musicIsBack a player that had paused goes on, so the assistant is done, whether it said something or not
     */
    fun isOver(now: Long, musicIsBack: Boolean = false, listening: () -> Boolean): Boolean {
        val heard = heardMs
        if (musicIsBack && now >= askAgainMs && (heard == null || now - heard >= SPEAKING_MS)) {
            if (!listening()) return true
            askAgainMs = now + ASK_MS
        }
        val quiet = if (heard != null) now - heard >= AFTER_REPLY_MS else now >= waitUntilMs
        if (!quiet) return false
        if (now - startMs >= LONGEST_MS || !listening()) return true
        heardMs = null
        waitUntilMs = now + THINK_MS
        return false
    }

    private companion object {
        const val FIRST_WAIT_MS = 20_000L
        const val ASK_MS = 500L
        const val SPEAKING_MS = 1_000L
        const val AFTER_REPLY_MS = 3_500L
        const val THINK_MS = 8_000L
        const val LONGEST_MS = 120_000L
    }
}
