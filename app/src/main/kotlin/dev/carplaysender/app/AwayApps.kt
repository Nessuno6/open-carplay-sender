package dev.carplaysender.app

import dev.carplaysender.launcher.SplitApps

/** Where on the car screen an app is, or was. */
sealed interface CarPlace {
    data object HomeMap : CarPlace
    data object Full : CarPlace
    data class Half(val split: SplitApps, val fraction: Float) : CarPlace
}

data class PlacedApp(val packageName: String, val taskId: Int, val place: CarPlace)

/** One step of bringing apps back to the car. */
sealed interface Return {
    data class HomeMap(val packageName: String) : Return
    data class Full(val packageName: String) : Return
    data class Split(val split: SplitApps, val fraction: Float) : Return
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
                    val other = place.split.otherThan(app.packageName)
                    // If the other half was closed meanwhile, do not open it again.
                    if (other in onCar || other in packages) Return.Split(place.split, place.fraction) else Return.Full(app.packageName)
                }
            }
            steps.remove(step)
            steps += step
        }
        away = emptyList()
        return steps
    }
}

fun SplitApps.otherThan(packageName: String): String = if (packageName == first) second else first
