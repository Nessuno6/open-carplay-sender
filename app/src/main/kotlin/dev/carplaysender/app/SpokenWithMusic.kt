package dev.carplaysender.app

/**
 * Navigation and other announcements on their way into the music, for cars that play nothing from the stream that is
 * meant for them. One thread adds what is spoken, another one takes it along with the music.
 */
internal class SpokenWithMusic(private val musicChannels: Int) {
    private class Piece(val pcm: ByteArray, val since: Long)

    private val waiting = ArrayDeque<Piece>()
    /** How much of the first piece is used up. */
    private var used = 0

    /** Takes [length] bytes of 16-bit little-endian mono sound, at the speed of the music. */
    @Synchronized
    fun add(pcm: ByteArray, length: Int, now: Long) {
        waiting.addLast(Piece(pcm.copyOf(length), now))
    }

    /** Whether there is something to say. What waited too long, for instance during a call, is forgotten. */
    @Synchronized
    fun isWaiting(now: Long): Boolean {
        while (waiting.isNotEmpty() && now - waiting.first().since > TOO_OLD_MS) next()
        return waiting.isNotEmpty()
    }

    @Synchronized
    fun clear() {
        waiting.clear()
        used = 0
    }

    /** Speaks over the first [length] bytes of [music], on all its channels, as loud as both fit. */
    @Synchronized
    fun mixInto(music: ByteArray, length: Int) {
        for (frame in 0 until length / 2 / musicChannels) {
            while (waiting.isNotEmpty() && used + 1 >= waiting.first().pcm.size) next()
            val piece = waiting.firstOrNull()?.pcm ?: return
            val said = sample(piece, used)
            used += 2
            for (channel in 0 until musicChannels) {
                val at = (frame * musicChannels + channel) * 2
                val both = (sample(music, at) + said).coerceIn(-32768, 32767)
                music[at] = both.toByte()
                music[at + 1] = (both shr 8).toByte()
            }
        }
    }

    private fun next() {
        waiting.removeFirst()
        used = 0
    }

    private fun sample(pcm: ByteArray, at: Int) = (pcm[at].toInt() and 0xFF) or (pcm[at + 1].toInt() shl 8)

    private companion object {
        const val TOO_OLD_MS = 3_000L
    }
}
