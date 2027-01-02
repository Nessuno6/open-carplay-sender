package dev.carplaysender.protocol.net

import dev.carplaysender.protocol.api.ByteStreamTransport

/**
 * How long to wait before calling a car over Bluetooth. Some cars, such as a BYD Sealion 7 and a Geely
 * Cityray, take every call and hang up without a word. The BYD only worked when it was left alone to
 * connect by itself, so after a few such calls the next ones come rarely.
 */
class DialPatience(private val usualMs: Long = 2_500L, private val patientMs: Long = 60_000L, private val most: Int = 3) {
    private var hungUp = 0
    @Volatile private var unanswered = false

    /** For the next call, which also settles how the last one went. */
    @Synchronized
    fun nextDelayMs(): Long {
        if (unanswered) hungUp++
        unanswered = false
        return if (isPatient) patientMs else usualMs
    }

    /** True once the car hung up too often. */
    val isPatient: Boolean @Synchronized get() = hungUp >= most

    /** Watches a [connection] to the car, [dialled] by the phone or opened by the car, for the first sign of life. */
    fun watch(connection: ByteStreamTransport, dialled: Boolean): ByteStreamTransport {
        if (!dialled) {
            reset()
            return connection
        }
        unanswered = true
        return object : ByteStreamTransport by connection {
            override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                connection.read(buffer, offset, length).also { if (it > 0 && unanswered) reset() }
        }
    }

    @Synchronized
    private fun reset() {
        hungUp = 0
        unanswered = false
    }
}
