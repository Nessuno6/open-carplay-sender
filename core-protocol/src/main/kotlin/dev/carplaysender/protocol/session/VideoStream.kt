package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.rtsp.CarPlayVideoHeader
import kotlinx.coroutines.channels.Channel
import java.io.IOException

/**
 * Sends one H.264 screen stream. The encoder thread calls [submitConfig] and [submitFrame], which
 * never block; [run] encrypts and writes. When the network falls behind, whole frames are dropped
 * up to the next keyframe, because a decoder cannot use a stream with holes in it.
 *
 * The connection can be exchanged while the encoder goes on: [stop] ends the current one and [restart]
 * continues on a new one, which starts with the configuration and a keyframe.
 */
class VideoStream(
    transport: ByteStreamTransport,
    key: ByteArray,
    private val clock: MediaClock,
    private val onKeyFrameNeeded: () -> Unit
) {
    private class Packet(val opcode: Int, val body: ByteArray, val ntp: Long)

    private class Connection(val transport: ByteStreamTransport, val key: ByteArray) {
        val queue = Channel<Packet>(QUEUE_PACKETS)
        var frameCounter = 0L
    }

    /** Null while stopped. */
    private var connection: Connection? = Connection(transport, key)
    private var waitingForKeyFrame = false
    private var config: ByteArray? = null

    @Volatile var sentFrames = 0L; private set
    @Volatile var sentBytes = 0L; private set
    @Volatile var droppedFrames = 0L; private set
    @Volatile var sentHeartbeats = 0L; private set

    /** Submits the stream's parameter sets (raw NAL units, no start codes). */
    @Synchronized
    fun submitConfig(sps: ByteArray, pps: ByteArray) {
        submitConfig(CarPlayVideoHeader.buildAvcC(sps, pps).also { config = it })
    }

    /** Sends the configuration again, for a car that shows CarPlay again and may have closed its decoder. Needs a keyframe next. */
    @Synchronized
    fun repeatConfig() { config?.let(::submitConfig) }

    private fun submitConfig(avcC: ByteArray) {
        val queue = connection?.queue ?: return
        val packet = Packet(CarPlayVideoHeader.OPCODE_CODEC_DATA, avcC, clock.nowNtp())
        if (queue.trySend(packet).isSuccess) return
        // The stream is unusable without its configuration, so it replaces everything still queued.
        while (true) {
            val stale = queue.tryReceive().getOrNull() ?: break
            if (stale.opcode == CarPlayVideoHeader.OPCODE_VIDEO_FRAME) droppedFrames++
        }
        queue.trySend(packet)
        waitingForKeyFrame = true
        onKeyFrameNeeded()
    }

    /** Submits one access unit in Annex-B form. */
    @Synchronized
    fun submitFrame(annexB: ByteArray, isKeyFrame: Boolean) {
        val queue = connection?.queue ?: return
        if (waitingForKeyFrame && !isKeyFrame) {
            droppedFrames++
            return
        }
        val packet = Packet(CarPlayVideoHeader.OPCODE_VIDEO_FRAME, CarPlayVideoHeader.annexBToAvcc(annexB), clock.nowNtp())
        if (packet.body.isEmpty()) return
        waitingForKeyFrame = queue.trySend(packet).isFailure
        if (waitingForKeyFrame) {
            droppedFrames++
            onKeyFrameNeeded()
        }
    }

    /**
     * Submits a plaintext screen-stream keepalive packet (`opcode=5` with stats bplist when
     * [statsBody] is non-null, or `opcode=2` empty keepalive otherwise). Never encrypted and
     * never advances the ChaCha20 frame nonce.
     */
    @Synchronized
    fun submitHeartbeat(statsBody: ByteArray? = null) {
        val packet = if (statsBody != null) {
            Packet(CarPlayVideoHeader.OPCODE_HEARTBEAT_WITH_BODY, statsBody, clock.nowNtp())
        } else {
            Packet(CarPlayVideoHeader.OPCODE_HEARTBEAT, ByteArray(0), clock.nowNtp())
        }
        connection?.queue?.trySend(packet)
    }

    /** Ends the connection on purpose, so [run] returns. Frames are ignored until [restart]. */
    @Synchronized
    fun stop() {
        val old = connection ?: return
        connection = null
        old.queue.close()
        old.transport.close()
    }

    /** Continues on a new connection; [run] has to be called for it. */
    @Synchronized
    fun restart(transport: ByteStreamTransport, key: ByteArray) {
        stop()
        connection = Connection(transport, key)
        config?.let(::submitConfig)
        waitingForKeyFrame = true
        onKeyFrameNeeded()
    }

    /** Sends on the current connection until that ends. Returns true if it ended because of [stop]. */
    suspend fun run(): Boolean {
        val current = synchronized(this) { connection } ?: return true
        fun stopped() = synchronized(this) { connection !== current }
        try {
            send(current)
        } catch (e: IOException) {
            if (!stopped()) throw e
        }
        return stopped()
    }

    private suspend fun send(connection: Connection) {
        val (transport, queue) = connection.transport to connection.queue
        try {
            for (packet in queue) {
                val wire = encode(packet, connection)
                transport.write(wire)
                transport.flush()
                sentBytes += wire.size
                when (packet.opcode) {
                    CarPlayVideoHeader.OPCODE_VIDEO_FRAME -> sentFrames++
                    CarPlayVideoHeader.OPCODE_HEARTBEAT,
                    CarPlayVideoHeader.OPCODE_HEARTBEAT_WITH_BODY -> sentHeartbeats++
                }
            }
        } finally {
            queue.close()
            transport.close()
        }
    }

    private fun encode(packet: Packet, connection: Connection): ByteArray {
        if (packet.opcode != CarPlayVideoHeader.OPCODE_VIDEO_FRAME) {
            return CarPlayVideoHeader(packet.body.size, packet.opcode, timestamp = packet.ntp).encode() + packet.body
        }
        // The whole 128-byte header is authenticated, including the sealed size it announces.
        val header = CarPlayVideoHeader(packet.body.size + TAG_BYTES, packet.opcode, timestamp = packet.ntp).encode()
        val nonce = CryptoPrimitives.hapCounterNonce(connection.frameCounter++)
        return header + CryptoPrimitives.chacha20Poly1305Encrypt(connection.key, nonce, packet.body, header)
    }

    private companion object {
        const val QUEUE_PACKETS = 6
        const val TAG_BYTES = 16
    }
}
