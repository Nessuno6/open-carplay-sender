package dev.carplaysender.protocol.net

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Connections that arrived and wait for someone to use them, by the address they came from.
 *
 * A car that connects again has given up on its earlier connection, so only the newest one of an
 * address is worth using; the others are closed.
 */
class Arrivals<T : AutoCloseable> : AutoCloseable {
    private class Arrival<T>(val address: String, val connection: T)

    private val waiting = MutableStateFlow<List<Arrival<T>>>(emptyList())
    @Volatile private var closed = false

    fun add(address: String, connection: T) {
        waiting.getAndUpdate { list -> list.filter { it.address != address } + Arrival(address, connection) }
            .filter { it.address == address }.forEach { it.close() }
        if (closed) close() // arrived while closing
    }

    /** Takes the newest connection, from [address] if given. Closes those of other addresses. */
    suspend fun take(address: String? = null, onIgnored: (String) -> Unit = {}): Pair<String, T> {
        while (true) {
            waiting.first { it.isNotEmpty() }
            val all = waiting.getAndUpdate { emptyList() }
            val chosen = all.lastOrNull { address == null || it.address == address }
            for (other in all) if (other !== chosen) {
                if (address != null && other.address != address) onIgnored(other.address)
                other.close()
            }
            if (chosen != null) return chosen.address to chosen.connection
        }
    }

    /** Suspends until [address] has a connection waiting, and leaves it there. */
    suspend fun await(address: String) {
        waiting.first { list -> list.any { it.address == address } }
    }

    override fun close() {
        closed = true
        waiting.getAndUpdate { emptyList() }.forEach { it.close() }
    }

    private fun Arrival<T>.close() {
        runCatching { connection.close() }
    }
}
