package dev.carplaysender.protocol.net

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.DatagramTransport
import dev.carplaysender.protocol.api.ReceivedDatagram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resumeWithException

/** Runs blocking I/O off the caller's thread; cancelling the coroutine closes [resource] to unblock it. */
suspend fun <T> blockingIo(resource: AutoCloseable, block: () -> T): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { resource.close() } }
    Dispatchers.IO.asExecutor().execute {
        try {
            // If the caller was cancelled meanwhile, nobody else can close what [block] opened.
            cont.resume(block()) { _, value, _ -> (value as? AutoCloseable)?.let { runCatching { it.close() } } }
        } catch (e: Throwable) {
            cont.resumeWithException(e)
        }
    }
}

/** Adapts a pair of blocking streams, e.g. a TCP or RFCOMM socket's, to [ByteStreamTransport]. */
class BlockingStreamTransport(
    private val input: InputStream,
    private val output: OutputStream,
    private val onClose: () -> Unit
) : ByteStreamTransport {
    constructor(socket: Socket) : this(socket.getInputStream(), socket.getOutputStream(), socket::close)

    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        blockingIo(this) { input.read(buffer, offset, length) }

    override suspend fun write(data: ByteArray, offset: Int, length: Int) =
        blockingIo(this) { output.write(data, offset, length) }

    override suspend fun flush() = blockingIo(this) { output.flush() }

    override fun close() = onClose()
}

class UdpTransport(private val socket: DatagramSocket) : DatagramTransport {
    private val addresses = ConcurrentHashMap<String, InetAddress>()
    override val localPort: Int get() = socket.localPort

    override suspend fun send(host: String, port: Int, payload: ByteArray) =
        blockingIo(this) {
            val address = addresses.computeIfAbsent(host) { InetAddress.getByName(it) }
            socket.send(DatagramPacket(payload, payload.size, address, port))
        }

    override suspend fun receive(buffer: ByteArray): ReceivedDatagram = blockingIo(this) {
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        ReceivedDatagram(packet.address.hostAddress, packet.port, packet.length)
    }

    override fun close() = socket.close()
}
