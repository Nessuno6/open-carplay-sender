package dev.carplaysender.protocol.iap2

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.session.ProtocolLog
import java.io.IOException

/**
 * The device (phone) end of an iAP2 link: detection, SYN negotiation, acknowledgement and
 * control-message framing. Not thread-safe; one coroutine drives it.
 *
 * Runs over RFCOMM, which already delivers bytes reliably and in order, so a gap or a missing
 * acknowledgement means the peer is broken: the link fails instead of retransmitting.
 */
class Iap2DeviceLink(
    private val transport: ByteStreamTransport,
    private val log: ProtocolLog? = null,
    private val logTag: String = "IAP2"
) {
    private var received = ByteArray(0)
    private val chunk = ByteArray(4096)

    private var controlSession = 1
    private var peerMaxPacket = 0
    private var window = 1
    private var peerWantsAcks = true

    private var sentSeq = INITIAL_SEQUENCE
    /** A flow, because while [serve] runs another coroutine waits for it in [send]. */
    private val acked = MutableStateFlow(INITIAL_SEQUENCE)
    @Volatile private var receivedSeq = 0
    @Volatile private var serving = false
    private val sendLock = Mutex()
    private val writeLock = Mutex()

    private var controlBytes = ByteArray(0)
    private val inbox = ArrayDeque<Iap2ControlMessage>()

    private var handshakeLogging = false

    /** Completes detection and link negotiation. */
    suspend fun open() = reportingMalformed {
        handshakeLogging = true
        try {
            handshake()
        } finally {
            handshakeLogging = false
        }
    }

    private suspend fun handshake() {
        while (true) {
            val at = indexOfDetect()
            if (at >= 0) {
                received = received.copyOfRange(at + Iap2Constants.DETECT_SEQUENCE.size, received.size)
                log?.rx(logTag, "Received DETECT")
                write(Iap2Constants.DETECT_SEQUENCE)
                log?.tx(logTag, "Sent DETECT")
                break
            }
            // Some Bluetooth head units jump straight into iAP2 SYN (FF 5A) without DETECT.
            if (hasValidSynStart()) {
                log?.rx(logTag, "Received SYN directly (no DETECT)")
                break
            }
            if (received.size > MAX_DETECT_BYTES) throw IOException("Peer does not speak iAP2")
            fill()
        }

        var synAcked = false
        while (true) {
            val packet = nextPacket()
            log?.rx(logTag, "Link pkt flags=0x%02X seq=%d ack=%d sess=%d len=%d".format(
                packet.controlFlags, packet.seqNum, packet.ackNum, packet.sessionId, packet.payload.size
            ))
            when {
                packet.isRst -> throw IOException("Head unit reset the iAP2 link")
                packet.isSyn -> {
                    negotiate(packet)
                    val flags = Iap2Constants.CTRL_SYN or Iap2Constants.CTRL_ACK
                    write(Iap2LinkPacket(flags, sentSeq, receivedSeq, 0, packet.payload).encode())
                    log?.tx(logTag, "Sent SYN+ACK seq=$sentSeq ack=$receivedSeq sess=$controlSession")
                    synAcked = true
                }
                packet.isAck && synAcked && packet.ackNum == sentSeq -> {
                    acked.value = packet.ackNum
                    if (packet.payload.isNotEmpty()) accept(packet)
                    return
                }
            }
        }
    }

    /** While [serve] runs, this may be called from other coroutines, but not from its callback. */
    suspend fun send(message: Iap2ControlMessage) = reportingMalformed {
        sendLock.withLock {
            val bytes = message.encode()
            val limit = peerMaxPacket - Iap2Constants.HEADER_SIZE - 1
            for (offset in bytes.indices step limit) {
                if (serving) acked.first(::hasRoom) else while (!hasRoom(acked.value)) pump()
                val part = bytes.copyOfRange(offset, minOf(offset + limit, bytes.size))
                writeLock.withLock {
                    sentSeq = (sentSeq + 1) and 0xFF
                    write(Iap2LinkPacket(Iap2Constants.CTRL_ACK, sentSeq, receivedSeq, controlSession, part).encode())
                }
            }
        }
    }

    /** Waits until one more packet may be sent, for a coroutine that sends while another one is in [receive]. */
    suspend fun awaitRoom() { acked.first(::hasRoom) }

    private fun hasRoom(ackedSeq: Int) = !peerWantsAcks || ((sentSeq - ackedSeq) and 0xFF) < window

    /** Hands every further message to [onMessage]. Only this reads from now on. */
    suspend fun serve(onMessage: (Iap2ControlMessage) -> Unit): Nothing {
        serving = true
        while (true) onMessage(receive())
    }

    suspend fun receive(): Iap2ControlMessage = reportingMalformed {
        while (inbox.isEmpty()) pump()
        inbox.removeAt(0)
    }

    /** Bad bytes from the peer are a broken link to callers, like any other I/O failure. */
    private inline fun <T> reportingMalformed(block: () -> T): T = try {
        block()
    } catch (e: IllegalArgumentException) {
        throw IOException("Malformed iAP2 data: ${e.message}", e)
    }

    private fun negotiate(syn: Iap2LinkPacket) {
        val p = syn.payload
        require(p.size >= 13 && p[0].toInt() == 1) { "Unsupported iAP2 link parameters" }
        fun u8(i: Int) = p[i].toInt() and 0xFF
        window = u8(1).coerceAtLeast(1)
        peerMaxPacket = (u8(2) shl 8) or u8(3)
        require(peerMaxPacket >= 24) { "iAP2 packet size $peerMaxPacket is unusable" }
        peerWantsAcks = u8(9) != 0
        // Our SYN-ACK accepts the accessory's parameters unchanged, including its session ids.
        val control = (10..p.size - 3 step 3).firstOrNull { u8(it + 1) == SESSION_TYPE_CONTROL }
        controlSession = u8(requireNotNull(control) { "Head unit offers no iAP2 control session" })
        receivedSeq = syn.seqNum
    }

    /** Processes one packet from the peer. */
    private suspend fun pump() {
        val packet = nextPacket()
        if (packet.isRst) throw IOException("Head unit reset the iAP2 link")
        if (packet.isAck) acked.value = packet.ackNum
        if (packet.isSyn) {
            // Some head units (e.g. BMW/Mini EntryNav2) re-send SYN and expect a full SYN+ACK
            // with the negotiated link parameters rather than a bare ACK.
            negotiate(packet)
            val flags = Iap2Constants.CTRL_SYN or Iap2Constants.CTRL_ACK
            writeLock.withLock { write(Iap2LinkPacket(flags, sentSeq, receivedSeq, 0, packet.payload).encode()) }
        } else if (!packet.isEak && packet.payload.isNotEmpty()) {
            accept(packet)
        }
    }

    private suspend fun accept(packet: Iap2LinkPacket) {
        val distance = (packet.seqNum - receivedSeq) and 0xFF
        if (distance > 0x80 || distance == 0) { // a repeat
            acknowledge()
            return
        }
        if (distance != 1) throw IOException("iAP2 packet lost: expected ${receivedSeq + 1}, got ${packet.seqNum}")
        receivedSeq = packet.seqNum
        if (peerWantsAcks) acknowledge()
        if (packet.sessionId != controlSession) return

        controlBytes += packet.payload
        while (controlBytes.size >= 6) {
            val length = ((controlBytes[2].toInt() and 0xFF) shl 8) or (controlBytes[3].toInt() and 0xFF)
            require(length >= 6) { "Invalid CSM length: $length" }
            if (controlBytes.size < length) break
            inbox.addLast(Iap2ControlMessage.decode(controlBytes.copyOf(length)))
            controlBytes = controlBytes.copyOfRange(length, controlBytes.size)
        }
    }

    private suspend fun acknowledge() = writeLock.withLock {
        write(Iap2LinkPacket(Iap2Constants.CTRL_ACK, sentSeq, receivedSeq, 0).encode())
    }

    private suspend fun nextPacket(): Iap2LinkPacket {
        while (true) {
            val start = (0 until received.size - 1).firstOrNull {
                received[it] == Iap2Constants.SOP_MSB && received[it + 1] == Iap2Constants.SOP_LSB
            }
            if (start == null) {
                // Keep a trailing 0xFF, which may begin the next packet; drop repeated detection bytes.
                received = received.takeLast(1).filter { it == Iap2Constants.SOP_MSB }.toByteArray()
            } else {
                if (start > 0) received = received.copyOfRange(start, received.size)
                if (received.size >= Iap2Constants.HEADER_SIZE) {
                    val length = ((received[2].toInt() and 0xFF) shl 8) or (received[3].toInt() and 0xFF)
                    val headerOk = Iap2LinkPacket.verifyChecksum(received, 0, Iap2Constants.HEADER_SIZE)
                    if (!headerOk || length < Iap2Constants.HEADER_SIZE) {
                        received = received.copyOfRange(2, received.size)
                        continue
                    }
                    if (received.size >= length) {
                        val packet = Iap2LinkPacket.decode(received.copyOf(length))
                        received = received.copyOfRange(length, received.size)
                        return packet
                    }
                }
            }
            fill()
        }
    }

    private suspend fun fill() {
        val count = transport.read(chunk)
        if (count < 0) throw IOException("Head unit closed the Bluetooth link")
        val slice = chunk.copyOf(count)
        if (handshakeLogging) {
            val hex = slice.take(32).joinToString(" ") { "%02X".format(it) }
            val suffix = if (slice.size > 32) " ..." else ""
            log?.rx(logTag, "Raw ($count B): $hex$suffix")
        }
        received += slice
    }

    private suspend fun write(bytes: ByteArray) {
        transport.write(bytes)
        transport.flush()
    }

    private fun hasValidSynStart(): Boolean {
        val start = (0 until received.size - 1).firstOrNull {
            received[it] == Iap2Constants.SOP_MSB && received[it + 1] == Iap2Constants.SOP_LSB
        } ?: return false
        if (received.size - start < Iap2Constants.HEADER_SIZE) return false
        val flags = received[start + 4].toInt() and 0xFF
        return (flags and Iap2Constants.CTRL_SYN) != 0 && Iap2LinkPacket.verifyChecksum(received, start, Iap2Constants.HEADER_SIZE)
    }

    private fun indexOfDetect(): Int {
        val marker = Iap2Constants.DETECT_SEQUENCE
        return (0..received.size - marker.size).firstOrNull { at -> marker.indices.all { received[at + it] == marker[it] } } ?: -1
    }

    private companion object {
        const val INITIAL_SEQUENCE = 0x2B
        const val SESSION_TYPE_CONTROL = 0
        const val MAX_DETECT_BYTES = 4096
    }
}
