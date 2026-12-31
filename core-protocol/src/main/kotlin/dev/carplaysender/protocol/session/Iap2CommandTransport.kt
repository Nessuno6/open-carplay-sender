package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ByteStreamTransport
import kotlinx.coroutines.channels.Channel
import java.io.ByteArrayOutputStream

/**
 * Adapts AirPlay RTSP `iAPSendMessage` commands (incoming on EventChannel, outgoing via
 * `POST /command`) into a [ByteStreamTransport] so [dev.carplaysender.protocol.iap2.Iap2Tunnel]
 * can drive legacy CarPlay head units (such as BMW/Mini EntryEVO on AirPlay 280.x) that tunnel
 * iAP2 over `/command` instead of DataStream type 130.
 */
internal class Iap2CommandTransport(
    private val sendPacket: suspend (ByteArray) -> Unit
) : ByteStreamTransport {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private var pending: ByteArray? = null
    private var pendingOffset = 0
    private val outgoing = ByteArrayOutputStream()

    /** Enqueues raw iAP2 bytes received inside an `iAPSendMessage` command without blocking. */
    fun feed(data: ByteArray) {
        if (data.isNotEmpty()) incoming.trySend(data)
    }

    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        var current = pending
        if (current == null || pendingOffset >= current.size) {
            current = incoming.receiveCatching().getOrNull() ?: return -1
            pending = current
            pendingOffset = 0
        }
        val count = minOf(length, current.size - pendingOffset)
        System.arraycopy(current, pendingOffset, buffer, offset, count)
        pendingOffset += count
        if (pendingOffset >= current.size) {
            pending = null
            pendingOffset = 0
        }
        return count
    }

    override suspend fun write(data: ByteArray, offset: Int, length: Int) {
        outgoing.write(data, offset, length)
    }

    override suspend fun flush() {
        if (outgoing.size() == 0) return
        val packet = outgoing.toByteArray()
        outgoing.reset()
        sendPacket(packet)
    }

    override fun close() {
        incoming.close()
    }
}
