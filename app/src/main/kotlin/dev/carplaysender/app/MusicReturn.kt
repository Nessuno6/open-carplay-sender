package dev.carplaysender.app

/**
 * Notices that music plays again while the assistant has the car's sound. Players pause for an assistant and go on
 * when it is done, which tells sooner than waiting for a reply: Gemini sometimes answers only in writing.
 */
internal class MusicReturn(startMs: Long) {
    private var silentSince: Long? = startMs
    private var audibleSince: Long? = null
    private var lastAudible = startMs
    private var paused = false

    fun heard(now: Long, audible: Boolean) {
        if (audible) {
            if (silentSince?.let { now - it >= PAUSE_MS } == true) paused = true
            silentSince = null
            lastAudible = now
            if (audibleSince == null) audibleSince = now
        } else {
            if (silentSince == null) silentSince = now
            if (now - lastAudible > GAP_MS) audibleSince = null
        }
    }

    /** Music that never stopped does not count, because its player does not care about the assistant. */
    fun isBack(now: Long): Boolean = paused && audibleSince?.let { now - it >= SURE_MS } == true

    private companion object {
        const val PAUSE_MS = 500L
        /** Between two notes. */
        const val GAP_MS = 300L
        const val SURE_MS = 700L
    }
}
