package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.DatagramTransport
import java.nio.ByteBuffer

/** This sender's media clock: monotonic, in NTP 32.32 fixed-point seconds since 1900. */
class MediaClock(private val nanoTime: () -> Long = System::nanoTime) {
    private val originNanos = nanoTime()
    private val originWallMillis = System.currentTimeMillis()

    fun nowNtp(): Long {
        val nanos = (originWallMillis % 1000) * 1_000_000 + (nanoTime() - originNanos)
        val seconds = originWallMillis / 1000 + NTP_UNIX_OFFSET + Math.floorDiv(nanos, NANOS)
        return (seconds shl 32) or ((Math.floorMod(nanos, NANOS) shl 32) / NANOS)
    }

    private companion object {
        const val NTP_UNIX_OFFSET = 2_208_988_800L
        const val NANOS = 1_000_000_000L
    }
}

/** Answers the head unit's clock-sync requests so it can follow [clock]. */
class TimingServer(
    private val socket: DatagramTransport,
    private val clock: MediaClock,
    private val peerHost: String,
    private val onFirstSync: ((String, Int) -> Unit)? = null
) {
    val port: Int get() = socket.localPort

    suspend fun serve(): Nothing {
        val buffer = ByteArray(128)
        var notified = false
        while (true) {
            val packet = socket.receive(buffer)
            val received = clock.nowNtp()
            if (packet.host != peerHost) continue
            reply(buffer.copyOf(packet.length), received)?.let {
                socket.send(packet.host, packet.port, it)
                if (!notified) {
                    notified = true
                    onFirstSync?.invoke(packet.host, packet.port)
                }
            }
        }
    }

    internal fun reply(request: ByteArray, receivedNtp: Long): ByteArray? {
        if (request.size < PACKET_BYTES || (request[1].toInt() and 0xFF) != REQUEST) return null
        return ByteBuffer.allocate(PACKET_BYTES)
            .put(0x80.toByte()).put(RESPONSE.toByte()).putShort(7).putInt(0)
            .put(request, TRANSMIT_OFFSET, 8) // originate = the requester's transmit time
            .putLong(receivedNtp)
            .putLong(clock.nowNtp())
            .array()
    }

    private companion object {
        const val PACKET_BYTES = 32
        const val TRANSMIT_OFFSET = 24
        const val REQUEST = 210
        const val RESPONSE = 211
    }
}
