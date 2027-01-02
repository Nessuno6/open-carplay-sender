package dev.carplaysender.protocol

import dev.carplaysender.protocol.net.OpenConnections
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class OpenConnectionsTest {
    @Test
    fun `closes everything, even what opens while it closes`() {
        repeat(50) {
            val closed = AtomicInteger()
            val connections = OpenConnections(AutoCloseable { closed.incrementAndGet() }, AutoCloseable { closed.incrementAndGet(); error("already gone") })
            val start = CountDownLatch(1)
            val adding = List(4) { thread { start.await(); repeat(100) { connections.add { closed.incrementAndGet() } } } }
            val closing = thread { start.await(); connections.close() }
            start.countDown()
            (adding + closing).forEach { it.join() }
            connections.close()
            assertEquals(402, closed.get())
        }
    }
}
