package dev.carplaysender.app

/**
 * Decides which windows to put in their place. Apps open some by themselves, such as WhatsApp its call screen, wherever
 * Android puts them. Each is corrected once, because it may be moved on purpose later. One that reaches outside the
 * area for apps covers our bars, so that is corrected again, but not for ever: an app may insist.
 */
internal class WindowPlacer {
    private val corrected = HashMap<Int, Int>()

    fun needsPlace(taskId: Int, outside: Boolean): Boolean {
        val times = corrected[taskId] ?: 0
        if (times > 0 && !(outside && times < MOST_TIMES)) return false
        corrected[taskId] = times + 1
        return true
    }

    /** Forgets windows that are closed. */
    fun keepOnly(open: Set<Int>) {
        corrected.keys.retainAll(open)
    }

    private companion object {
        const val MOST_TIMES = 4
    }
}
