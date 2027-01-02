package dev.carplaysender.app

/**
 * What to do when someone taps CarPlay in the car although CarPlay has the screen already. Then the car does not show
 * it, whatever it said before: a BYD Sealion 7 stayed on its own screen until CarPlay was started anew.
 */
class ScreenReturn(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class Answer {
        /** The tap belongs to a change that was just made. */
        NOTHING,
        /** Tell the car once more who has the screen. */
        TELL_AGAIN,
        /** That did not help, so start the video on a new stream. */
        NEW_STREAM
    }

    private var returnedAt = now()
    private var toldAt: Long? = null

    /** CarPlay got the screen. */
    @Synchronized
    fun onReturned() {
        returnedAt = now()
        toldAt = null
    }

    @Synchronized
    fun onWanted(): Answer {
        val time = now()
        if (time - returnedAt < SETTLE_MS) return Answer.NOTHING
        val told = toldAt
        if (told != null && time - told < SETTLE_MS) return Answer.NOTHING
        toldAt = time
        return if (told != null && time - told < AGAIN_MS) Answer.NEW_STREAM else Answer.TELL_AGAIN
    }

    private companion object {
        const val SETTLE_MS = 2_000L
        const val AGAIN_MS = 60_000L
    }
}
