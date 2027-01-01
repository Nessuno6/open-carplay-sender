package dev.carplaysender.protocol

import dev.carplaysender.protocol.net.Arrivals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArrivalsTest {
    private class Connection(val name: String) : AutoCloseable {
        var closed = false
        override fun close() { closed = true }
    }

    private val arrivals = Arrivals<Connection>()

    @Test
    fun `a car that connects again replaces its earlier connection`() = runTest {
        val old = Connection("old")
        val new = Connection("new")
        arrivals.add("car", old)
        arrivals.add("car", new)
        assertTrue(old.closed)
        assertEquals("car" to new, arrivals.take("car"))
        assertFalse(new.closed)
    }

    @Test
    fun `waits for the wanted car and turns others away`() = runTest {
        val ignored = mutableListOf<String>()
        val taken = async { arrivals.take("car", ignored::add) }
        val other = Connection("other")
        arrivals.add("headset", other)
        runCurrent()
        assertTrue(other.closed)
        assertEquals(listOf("headset"), ignored)
        assertFalse(taken.isCompleted)
        arrivals.add("car", Connection("mine"))
        assertEquals("mine", taken.await().second.name)
    }

    @Test
    fun `noticing a connection leaves it for whoever takes it`() = runTest {
        val noticed = async { arrivals.await("car") }
        runCurrent()
        assertFalse(noticed.isCompleted)
        arrivals.add("car", Connection("back"))
        noticed.await()
        assertEquals("back", arrivals.take().second.name)
    }

    @Test
    fun `closing closes what waits and what still arrives`() {
        val before = Connection("before").also { arrivals.add("car", it) }
        arrivals.close()
        val after = Connection("after").also { arrivals.add("car", it) }
        assertTrue(before.closed && after.closed)
    }
}
