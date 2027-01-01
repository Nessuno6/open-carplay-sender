package dev.carplaysender.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A car has one main audio channel, which music (type 102) and speech (type 100) share. Some cars, such
 * as a Mini, answer 400 to one while the other is open, so music has to be closed before speech starts.
 */
internal class MainAudioChannel {
    private val opening = Mutex()
    private val music = MutableStateFlow(false)

    /** Speech needs the channel: whoever plays music closes its stream and then calls [musicClosed]. */
    @Volatile var taken = false
        private set

    /** Runs [open], unless speech has the channel. */
    suspend fun <T : Any> openMusic(open: suspend () -> T?): T? = opening.withLock {
        if (taken) null else open().also { music.value = it != null }
    }

    fun musicClosed() {
        music.value = false
    }

    /** Returns once the music is closed; false if that took too long. */
    suspend fun take(): Boolean {
        taken = true
        return withTimeoutOrNull(CLOSE_MS) {
            opening.withLock { } // one that is just opening
            music.first { !it }
        } != null
    }

    fun release() {
        taken = false
    }

    private companion object {
        const val CLOSE_MS = 1_500L
    }
}
