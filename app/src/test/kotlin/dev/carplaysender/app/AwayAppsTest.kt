package dev.carplaysender.app

import dev.carplaysender.launcher.SplitApps
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AwayAppsTest {
    private val apps = AwayApps()
    private val split = SplitApps("maps", "music")
    private val half = CarPlace.Half(split, .6f)

    private fun update(onCar: Map<Int, String>, vararg onPhone: Int) = runBlocking { apps.update(onCar) { it in onPhone } }.map { it.packageName }

    @Test
    fun `an app opened on the phone is away until it is back on the car`() {
        apps.seen(listOf(PlacedApp("music", 1, CarPlace.Full)))
        assertEquals(emptyList<String>(), update(mapOf(1 to "music")))
        assertEquals(listOf("music"), update(emptyMap(), 1))
        apps.seen(emptyList())
        assertEquals("reported once", emptyList<String>(), update(emptyMap(), 1))
        assertEquals(listOf("music"), apps.packages)
        update(mapOf(1 to "music"))
        assertEquals(emptyList<String>(), apps.packages)
    }

    @Test
    fun `a closed app does not come back`() {
        apps.seen(listOf(PlacedApp("music", 1, CarPlace.Full)))
        assertEquals("closed on the car", emptyList<String>(), update(emptyMap()))
        apps.seen(listOf(PlacedApp("music", 2, CarPlace.Full)))
        update(emptyMap(), 2)
        apps.seen(emptyList())
        update(emptyMap())
        assertEquals("closed on the phone", emptyList<Return>(), apps.takeBack(emptySet()))
    }

    @Test
    fun `an app with a second window on the phone stays on the car`() {
        apps.seen(listOf(PlacedApp("chat", 1, CarPlace.Full)))
        assertEquals(emptyList<String>(), update(mapOf(5 to "chat"), 1))
        assertEquals(emptyList<String>(), apps.packages)
    }

    @Test
    fun `apps only on the phone are never taken`() {
        update(emptyMap(), 1, 2, 3)
        assertEquals(emptyList<Return>(), apps.takeBack(emptySet()))
    }

    @Test
    fun `half a split screen returns next to the other app`() {
        apps.seen(listOf(PlacedApp("maps", 1, half), PlacedApp("music", 2, half)))
        assertEquals(listOf("maps"), update(mapOf(2 to "music"), 1))
        assertEquals(listOf(Return.Split(split, .6f)), apps.takeBack(setOf("music")))
        assertEquals("only once", emptyList<Return>(), apps.takeBack(setOf("music")))
    }

    @Test
    fun `both halves return as one split screen`() {
        apps.seen(listOf(PlacedApp("maps", 1, half), PlacedApp("music", 2, half)))
        update(mapOf(2 to "music"), 1)
        apps.seen(listOf(PlacedApp("music", 2, half)))
        update(emptyMap(), 1, 2)
        assertEquals(listOf(Return.Split(split, .6f)), apps.takeBack(emptySet()))
    }

    @Test
    fun `half a split screen returns alone if the other app was closed`() {
        apps.seen(listOf(PlacedApp("maps", 1, half), PlacedApp("music", 2, half)))
        update(emptyMap(), 1)
        assertEquals(listOf(Return.Full("maps")), apps.takeBack(emptySet()))
    }

    @Test
    fun `one of three apps returns next to the others`() {
        val three = SplitApps("maps", "music", "chat")
        val place = CarPlace.Half(three, .7f, side = .4f)
        val all = listOf(PlacedApp("maps", 1, place), PlacedApp("music", 2, place), PlacedApp("chat", 3, place))
        apps.seen(all)
        update(mapOf(1 to "maps", 3 to "chat"), 2)
        assertEquals(listOf(Return.Split(three, .7f, side = .4f)), apps.takeBack(setOf("maps", "chat")))

        apps.seen(all)
        update(mapOf(3 to "chat"), 2)
        assertEquals("maps was closed", listOf(Return.Split(SplitApps("music", "chat"), .5f)), apps.takeBack(setOf("chat")))
    }

    @Test
    fun `the app that left last ends up on top`() {
        apps.seen(listOf(PlacedApp("maps", 1, CarPlace.HomeMap)))
        update(emptyMap(), 1)
        apps.seen(listOf(PlacedApp("music", 2, CarPlace.Full)))
        update(emptyMap(), 1, 2)
        assertEquals(listOf(Return.HomeMap("maps"), Return.Full("music")), apps.takeBack(emptySet()))
    }
}
