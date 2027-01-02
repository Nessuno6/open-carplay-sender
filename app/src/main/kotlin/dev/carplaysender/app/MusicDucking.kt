package dev.carplaysender.app

/**
 * Lowers the music while navigation or another announcement speaks. Android leaves that to the player, and not every
 * player or phone does it, so it happens here, in the sound on its way to the car.
 *
 * [onPrompt] and [apply] are called from two different threads, each always from the same one.
 */
internal class MusicDucking(private val sampleRate: Int, private val channels: Int) {
    @Volatile private var lowUntil = Long.MIN_VALUE
    private var soundSince = 0L
    private var lastSound = Long.MIN_VALUE / 2
    private var gain = 1f

    /** What the announcements' channel plays right now, silence included. */
    fun onPrompt(now: Long, audible: Boolean) {
        if (!audible) return
        if (now - lastSound > GAP_MS) soundSince = now
        lastSound = now
        // Something as short as a key's click is not worth it.
        if (now - soundSince >= SURE_MS) lowUntil = now + HOLD_MS
    }

    /** Changes the loudness of the first [length] bytes of 16-bit little-endian music, without a jump. */
    fun apply(pcm: ByteArray, length: Int, now: Long) {
        val target = if (now < lowUntil) LOW else 1f
        if (gain == 1f && target == 1f) return
        val down = (1f - LOW) / (sampleRate * DOWN_MS / 1_000f)
        val up = (1f - LOW) / (sampleRate * UP_MS / 1_000f)
        for (frame in 0 until length / 2 / channels) {
            gain = if (gain > target) maxOf(target, gain - down) else minOf(target, gain + up)
            for (channel in 0 until channels) {
                val at = (frame * channels + channel) * 2
                val sample = (pcm[at].toInt() and 0xFF) or (pcm[at + 1].toInt() shl 8)
                val quieter = (sample * gain).toInt()
                pcm[at] = quieter.toByte()
                pcm[at + 1] = (quieter shr 8).toByte()
            }
        }
    }

    private companion object {
        /** 12 dB less. */
        const val LOW = .25f
        const val SURE_MS = 200L
        /** Between two syllables. */
        const val GAP_MS = 150L
        /** Between two sentences, so that the music does not come and go. */
        const val HOLD_MS = 900L
        const val DOWN_MS = 150f
        const val UP_MS = 500f
    }
}
