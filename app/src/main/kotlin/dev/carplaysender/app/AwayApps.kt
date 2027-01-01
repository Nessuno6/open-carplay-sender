package dev.carplaysender.app

import dev.carplaysender.launcher.SplitApps

/** Where on the car screen an app is, or was. */
sealed interface CarPlace {
    data object HomeMap : CarPlace
    data object Full : CarPlace
    data class Half(val split: SplitApps, val fraction: Float, val side: Float = .5f) : CarPlace
}

data class PlacedApp(val packageName: String, val taskId: Int, val place: CarPlace)

/** One step of bringing apps back to the car. */
sealed interface Return {
    data class HomeMap(val packageName: String) : Return
    data class Full(val packageName: String) : Return
    data class Split(val split: SplitApps, val fraction: Float, val side: Float = .5f) : Return
}

/**
 * Remembers apps that were on the car screen until they were opened on the phone. Most apps have one
 * window only, so Android takes it off the car display then. An app that was closed is not away, and
 * neither is one that the user only ever opened on the phone.
 */
class AwayApps {
    private var onScreen = emptyList<PlacedApp>()
    private var away = emptyList<PlacedApp>()

    /** Oldest first. */
    val packages: List<String> get() = away.map { it.packageName }

    /** What is visible on the car screen now; only these apps can go away. */
    fun seen(apps: List<PlacedApp>) { onScreen = apps }

    /** Compares with the windows on the car now, by task id, and returns the apps that just left for the phone. */
    suspend fun update(onCar: Map<Int, String>, isOnPhone: suspend (taskId: Int) -> Boolean): List<PlacedApp> {
        val left = onScreen.filter { it.packageName !in onCar.values && isOnPhone(it.taskId) }
        val before = away.filter { old -> old.packageName !in onCar.values && left.none { it.packageName == old.packageName } && isOnPhone(old.taskId) }
        away = before + left
        return left
    }

    /** How to put everything back, the app to end up on top last. Forgets the apps, so that one that refuses is not asked for again. */
    fun takeBack(onCar: Set<String>): List<Return> {
        val steps = mutableListOf<Return>()
        for (app in away) {
            val step = when (val place = app.place) {
                CarPlace.HomeMap -> Return.HomeMap(app.packageName)
                CarPlace.Full -> Return.Full(app.packageName)
                is CarPlace.Half -> {
                    // Apps that were closed meanwhile are not opened again.
                    val rest = place.split.all.filter { it == app.packageName || it in onCar || it in packages }
                    place.split.keep(rest)?.let { Return.Split(it, if (rest[0] == place.split.first) place.fraction else .5f, if (it == place.split) place.side else .5f) } ?: Return.Full(app.packageName)
                }
            }
            steps.remove(step)
            steps += step
        }
        away = emptyList()
        return steps
    }
}

/** What is left of a split screen with only the apps in [rest], in the same order; null if that is less than two. */
fun SplitApps.keep(rest: Collection<String>): SplitApps? =
    all.filter(rest::contains).let { if (it.size < 2) null else SplitApps(it[0], it[1], it.getOrNull(2)) }
