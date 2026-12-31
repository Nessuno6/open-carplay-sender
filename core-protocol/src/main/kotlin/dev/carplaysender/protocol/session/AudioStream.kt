package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.DatagramTransport
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import java.io.IOException

/**
 * Sends one encrypted CarPlay UDP audio stream (types 100, 101 or 102) to the head unit.
 *
 * [submitFrame] never blocks; if the network stalls, the oldest queued packet is dropped so
 * latency stays bounded and we never burst into the receiver's jitter buffer.
 */
class AudioDownlinkStream(
    private val transport: DatagramTransport,
    private val host: String,
    private val dataPort: Int,
    private val controlPort: Int?,
    private val key: ByteArray,
    val streamType: Int,
    val format: AudioFormatSpec,
    private val ssrc: Int,
    private val clock: MediaClock
) {
    private class Frame(val payload: ByteArray, val samples: Int)

    private val queue = Channel<Frame>(QUEUE_PACKETS, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var sequence = 0
    private var timestamp = 0
    private var counter = 0L
    private var syncSequence = 0
    private var lastSyncNanos = 0L

    @Volatile var sentPackets = 0L; private set
    @Volatile var sentBytes = 0L; private set

    /** Enqueues one encoded frame (raw AAC AU, raw Opus packet, or BE PCM16 chunk). */
    fun submitFrame(payload: ByteArray, samples: Int = format.samplesPerPacket) {
        if (payload.isEmpty()) return
        queue.trySend(Frame(payload, samples))
    }

    suspend fun run() {
        try {
            for (frame in queue) {
                val rtpTime = timestamp
                val wire = AudioPacketCodec.seal(
                    key32 = key,
                    payloadType = streamType,
                    sequence = sequence,
                    timestamp = rtpTime,
                    ssrc = ssrc,
                    counter = counter++,
                    payload = frame.payload
                )
                sequence = (sequence + 1) and 0xFFFF
                timestamp += frame.samples

                sendTimingSyncIfDue(rtpTime)
                transport.send(host, dataPort, wire)
                sentPackets++
                sentBytes += wire.size
            }
        } finally {
            queue.close()
            runCatching { transport.close() }
        }
    }

    private suspend fun sendTimingSyncIfDue(rtpTime: Int) {
        val port = controlPort?.takeIf { it in 1..65535 } ?: return
        val now = System.nanoTime()
        val first = lastSyncNanos == 0L
        if (!first && now - lastSyncNanos < SYNC_INTERVAL_NANOS) return
        lastSyncNanos = now
        val sync = AudioPacketCodec.buildTimingSync(
            first = first,
            sequence = syncSequence++,
            rtpTime = rtpTime,
            ntpTime = clock.nowNtp(),
            nextRtpTime = rtpTime
        )
        runCatching { transport.send(host, port, sync) }
    }

    fun close() {
        queue.close()
        runCatching { transport.close() }
    }

    private companion object {
        const val QUEUE_PACKETS = 16
        const val SYNC_INTERVAL_NANOS = 1_000_000_000L
    }
}

/**
 * Receives and decrypts car microphone RTP packets sent by the head unit to the phone's UDP port.
 * Accepts packets from [peerHost] regardless of source port, as head units transmit from an
 * ephemeral socket rather than their advertised dataPort.
 */
class AudioUplinkStream(
    private val transport: DatagramTransport,
    private val peerHost: String,
    private val key: ByteArray,
    val format: AudioFormatSpec,
    private val onFrame: (OpenedAudioPacket) -> Unit
) {
    val localPort: Int get() = transport.localPort

    @Volatile var receivedPackets = 0L; private set
    @Volatile var invalidPackets = 0L; private set

    suspend fun run() {
        val buffer = ByteArray(AudioPacketCodec.MAX_DATAGRAM_BYTES)
        try {
            while (true) {
                val packet = transport.receive(buffer)
                if (packet.host != peerHost) continue
                if (packet.length < AudioPacketCodec.OVERHEAD_BYTES) {
                    invalidPackets++
                    continue
                }
                val opened = try {
                    AudioPacketCodec.open(key, buffer, packet.length)
                } catch (_: IllegalArgumentException) {
                    invalidPackets++
                    continue
                }
                receivedPackets++
                onFrame(opened)
            }
        } catch (_: IOException) {
            // Socket closed on stream teardown.
        } finally {
            runCatching { transport.close() }
        }
    }

    fun close() {
        runCatching { transport.close() }
    }
}

/** One active CarPlay audio stream returned by [SessionControl.openAudioStream]. */
class ActiveAudioStream(
    val type: Long,
    val audioType: String,
    val format: AudioFormatSpec,
    val connectionId: Long,
    val downlink: AudioDownlinkStream,
    val uplink: AudioUplinkStream?
)
