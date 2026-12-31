package dev.carplaysender.protocol.api

import kotlinx.coroutines.flow.Flow

/**
 * Platform-agnostic bidirectional byte stream (RFCOMM socket or network-bound TCP socket).
 * [read] returns -1 at end of stream. Cancelling a pending call closes the transport, because
 * blocking sockets cannot be interrupted any other way.
 */
interface ByteStreamTransport : AutoCloseable {
    suspend fun read(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size): Int
    suspend fun write(data: ByteArray, offset: Int = 0, length: Int = data.size)
    suspend fun flush()
}

/** Platform-agnostic UDP datagram transport for RTP audio & timing channels. */
interface DatagramTransport : AutoCloseable {
    val localPort: Int
    suspend fun send(host: String, port: Int, payload: ByteArray)
    suspend fun receive(buffer: ByteArray): ReceivedDatagram
}

data class ReceivedDatagram(val host: String, val port: Int, val length: Int)

data class DiscoveredReceiver(
    val name: String,
    val host: String,
    val port: Int,
    val txtRecords: Map<String, String> = emptyMap()
)

data class WifiCredentials(
    val ssid: String,
    val passphrase: String,
    val channel: Int? = null,
    val bssid: String? = null
)

interface ReceiverDiscovery {
    fun discover(serviceTypes: List<String> = listOf("_airplay._tcp", "_carplay-ctrl._tcp")): Flow<DiscoveredReceiver>
}

interface NetworkBinder {
    suspend fun connectToCarAp(credentials: WifiCredentials)
    suspend fun openTcp(host: String, port: Int): ByteStreamTransport
    suspend fun openUdp(bindPort: Int = 0): DatagramTransport
    suspend fun release()
}
