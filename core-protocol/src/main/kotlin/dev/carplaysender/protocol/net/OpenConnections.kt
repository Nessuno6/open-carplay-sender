package dev.carplaysender.protocol.net

/**
 * The connections of one session, which all have to be closed with it. One that opens while the session
 * is already ending is closed right away. Safe to use from several threads.
 */
internal class OpenConnections(vararg first: AutoCloseable) : AutoCloseable {
    private val open = first.toMutableList()
    private var closed = false

    @Synchronized
    fun add(connection: AutoCloseable) {
        if (closed) runCatching { connection.close() } else open += connection
    }

    @Synchronized
    override fun close() {
        closed = true
        open.forEach { runCatching { it.close() } }
        open.clear()
    }
}
