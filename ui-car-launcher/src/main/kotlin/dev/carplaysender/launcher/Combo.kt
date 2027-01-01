package dev.carplaysender.launcher

/**
 * Two or three apps that open together. The first takes [share] percent of the screen; the others
 * divide the rest equally. A slot is a package, or [MAP] or [MUSIC] for whichever app is chosen for that.
 */
data class Combo(val slots: List<String>, val share: Int = 70) {
    /** Null if an app is missing, or the same one would be needed twice. */
    fun apps(catalog: AppCatalog?, settings: CarSettings): SplitApps? {
        val apps = slots.mapNotNull {
            when (it) {
                MAP -> catalog?.mapApp(settings)
                MUSIC -> catalog?.musicApp(settings)
                else -> catalog?.find(it)
            }?.packageName
        }
        if (apps.size != slots.size || apps.size !in 2..3 || apps.distinct().size != apps.size) return null
        return SplitApps(apps[0], apps[1], apps.getOrNull(2))
    }

    internal fun encode() = (listOf("$share") + slots).joinToString("|")

    companion object {
        const val MAP = "@map"
        const val MUSIC = "@music"
        /** More would not fit next to the other buttons. */
        const val MOST = 4
        val SHARES = listOf(50, 60, 70, 75)
        val DEFAULTS = listOf(Combo(listOf(MAP, MUSIC)), Combo(listOf(MAP, MUSIC, FAVOURITES_APP)), Combo(listOf(MAP, FAVOURITES_APP)))

        internal fun decode(line: String): Combo? {
            val parts = line.split('|')
            val share = parts[0].toIntOrNull()?.takeIf { it in 25..75 } ?: return null
            val slots = parts.drop(1).filter { it.isNotEmpty() }
            return if (slots.size in 2..3) Combo(slots, share) else null
        }
    }
}
