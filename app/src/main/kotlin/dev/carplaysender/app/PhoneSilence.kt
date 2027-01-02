package dev.carplaysender.app

/**
 * Keeps the phone itself quiet during a call in the car, or the user hears the other person twice. Should that take the
 * sound away from the car too, the phone may sound again, because a call nobody hears is worse.
 *
 * @param silence makes the phone quiet or lets it sound
 */
internal class PhoneSilence(private val silence: (Boolean) -> Unit) {
    private var silent = false
    private var silentSince = 0L
    /** The car got sound although the phone was quiet, so nothing is wrong when it is quiet for a while. */
    private var works = false
    private var undone = false
    private var quietSince: Long? = null

    /**
     * @param hasSound whether the call gave any sound at all just now
     * @param ringing whether the other person has yet to answer; null if that is unknown
     */
    fun onSound(hasSound: Boolean, ringing: Boolean?, now: Long) {
        if (!silent) {
            // Once it is answered or someone speaks. While it rings, the tone is taken from the phone in another way.
            if (!undone && (ringing == false || hasSound)) set(true, now)
            return
        }
        if (hasSound) {
            if (now - silentSince > SURE_MS) works = true
            quietSince = null
        } else if (!works && ringing != true) {
            val since = quietSince ?: now.also { quietSince = it }
            if (now - since >= PATIENCE_MS) {
                undone = true
                set(false, now)
            }
        }
    }

    private fun set(on: Boolean, now: Long) {
        silent = on
        silentSince = now
        quietSince = null
        silence(on)
    }

    private companion object {
        /** What was on its way when the phone became quiet does not count. */
        const val SURE_MS = 1_000L
        const val PATIENCE_MS = 6_000L
    }
}
