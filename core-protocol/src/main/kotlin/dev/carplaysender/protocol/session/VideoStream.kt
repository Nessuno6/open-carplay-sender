package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.rtsp.CarPlayVideoHeader
import kotlinx.coroutines.channels.Channel

/**
 * Sends one H.264 screen stream. The encoder thread calls [submitConfig] and [submitFrame], which
 * never block; [run] encrypts and writes. When the network falls behind, whole frames are dropped
 * up to the next keyframe, because a decoder cannot use a stream with holes in it.
 */
class VideoStream(
    private val transport: ByteStreamTransport,
    private val key: ByteArray,
    private val clock: MediaClock,
    private val onKeyFrameNeeded: () -> Unit
) {
    private class Packet(val opcode: Int, val body: ByteArray, val ntp: Long)

    private val queue = Channel<Packet>(QUEUE_PACKETS)
    private var waitingForKeyFrame = false
    private var frameCounter = 0L

    @Volatile var sentFrames = 0L; private set
    @Volatile var sentBytes = 0L; private set
    @Volatile var droppedFrames = 0L; private set
    @Volatile var sentHeartbeats = 0L; private set

    /** Submits the stream's parameter sets (raw NAL units, no start codes). */
    @Synchronized
    fun submitConfig(sps: ByteArray, pps: ByteArray) {
        val packet = Packet(CarPlayVideoHeader.OPCODE_CODEC_DATA, CarPlayVideoHeader.buildAvcC(sps, pps), clock.nowNtp())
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
        queue.trySend(packet)
    }

    suspend fun run() {
        try {
            for (packet in queue) {
                val wire = encode(packet)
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

    private fun encode(packet: Packet): ByteArray {
        if (packet.opcode != CarPlayVideoHeader.OPCODE_VIDEO_FRAME) {
            return CarPlayVideoHeader(packet.body.size, packet.opcode, timestamp = packet.ntp).encode() + packet.body
        }
        // The whole 128-byte header is authenticated, including the sealed size it announces.
        val header = CarPlayVideoHeader(packet.body.size + TAG_BYTES, packet.opcode, timestamp = packet.ntp).encode()
        val nonce = CryptoPrimitives.hapCounterNonce(frameCounter++)
        return header + CryptoPrimitives.chacha20Poly1305Encrypt(key, nonce, packet.body, header)
    }

    private companion object {
        const val QUEUE_PACKETS = 6
        const val TAG_BYTES = 16
    }
}
