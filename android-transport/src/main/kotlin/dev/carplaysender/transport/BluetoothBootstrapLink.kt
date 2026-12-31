package dev.carplaysender.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.iap2.Iap2Constants
import dev.carplaysender.protocol.net.BlockingStreamTransport
import dev.carplaysender.protocol.net.blockingIo
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID

/**
 * Opens the iAP2 RFCOMM link with one paired head unit, or advertises the CarPlay & Wireless iAP
 * SDP services to any head unit during initial pairing.
 *
 * BMW / Mini NBT Evo head units look for BOTH the CarPlay capability UUID
 * (`2d8d2466-e14d-451c-88bc-7301abea291a`) and the Wireless iAP UUID
 * (`00000000-deca-fade-deca-deafdecacafe`) in the phone's SDP/EIR records before initiating a
 * wireless CarPlay connection. Registering all advertised iPhone iAP2/CarPlay UUIDs together
 * ensures the car sees the phone as CarPlay-capable.
 *
 * Requires BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class BluetoothBootstrapLink(private val adapter: BluetoothAdapter, private val log: ProtocolLog) {

    suspend fun connect(device: BluetoothDevice, listenOnly: Boolean = false): ByteStreamTransport = coroutineScope {
        val advertised = device.uuids.orEmpty().joinToString(", ") { it.uuid.toString() }
        if (advertised.isNotEmpty()) {
            log.info("BT", "Head unit services: $advertised")
        }
        val connected = CompletableDeferred<BluetoothSocket>()
        val attempts = launch {
            launch { listenAll(expectedAddress = device.address, connected = connected) }
            if (!listenOnly && publishesAccessoryService(device)) {
                launch {
                    delay(DIAL_DELAY_MS)
                    dial(device, connected)
                }
            }
        }
        val socket = connected.await()
        attempts.cancel()
        log.info("BT", "Connected to the head unit")
        BlockingStreamTransport(socket.inputStream, socket.outputStream, socket::close)
    }

    /**
     * Publishes the Wireless iAP + CarPlay SDP records and accepts the first connecting head unit.
     * Used while the phone is discoverable so a new car sees the CarPlay services during pairing.
     */
    suspend fun acceptAny(): Pair<BluetoothDevice, ByteStreamTransport> = coroutineScope {
        val connected = CompletableDeferred<BluetoothSocket>()
        val listener = launch { listenAll(expectedAddress = null, connected = connected) }
        val socket = connected.await()
        listener.cancel()
        val remote = socket.remoteDevice
        log.info("BT", "Accepted connection from ${remote.name ?: remote.address}")
        remote to BlockingStreamTransport(socket.inputStream, socket.outputStream, socket::close)
    }

    private suspend fun listenAll(expectedAddress: String?, connected: CompletableDeferred<BluetoothSocket>) = coroutineScope {
        val servers = mutableListOf<Pair<String, BluetoothServerSocket>>()
        try {
            // Primary Wireless iAP service must succeed.
            servers += SERVICE_IAP2 to adapter.listenUsingRfcommWithServiceRecord(
                SERVICE_IAP2,
                UUID.fromString(Iap2Constants.UUID_IAP2_DEVICE)
            )
            // Additional CarPlay capability & iAP2 v2 SDP records checked by BMW/Mini NBT Evo.
            EXTRA_SERVICES.forEach { (name, uuid) ->
                runCatching {
                    adapter.listenUsingRfcommWithServiceRecord(name, UUID.fromString(uuid))
                }.onSuccess { servers += name to it }
                    .onFailure { log.info("BT", "Could not register $name SDP record: ${it.message}") }
            }
            val names = servers.joinToString(" + ") { it.first }
            val mode = if (expectedAddress == null) "Advertising $names; waiting for a head unit to pair & connect"
            else "Advertising $names; waiting for the head unit to connect"
            log.info("BT", mode)

            servers.forEach { (name, server) ->
                launch {
                    acceptLoop(name, server, expectedAddress, connected)
                }
            }
            connected.await()
        } finally {
            servers.forEach { (_, s) -> runCatching { s.close() } }
        }
    }

    private suspend fun acceptLoop(
        serviceName: String,
        server: BluetoothServerSocket,
        expectedAddress: String?,
        connected: CompletableDeferred<BluetoothSocket>
    ) {
        try {
            while (!connected.isCompleted) {
                val socket = blockingIo(server) { server.accept() }
                val remote = socket.remoteDevice
                if (expectedAddress == null || remote.address == expectedAddress) {
                    log.rx("BT", "Incoming connection on $serviceName from ${remote.name ?: remote.address}")
                    if (!connected.complete(socket)) socket.close()
                    return
                }
                log.info("BT", "Ignored $serviceName connection from ${remote.name ?: remote.address}")
                socket.close()
            }
        } catch (_: IOException) {
            // Closed when another listener or dial wins, or when cancelled.
        }
    }

    private suspend fun dial(device: BluetoothDevice, connected: CompletableDeferred<BluetoothSocket>) {
        val uuid = UUID.fromString(Iap2Constants.UUID_IAP2_ACCESSORY)
        val secureOk = tryDial("secure", { device.createRfcommSocketToServiceRecord(uuid) }, connected)
        if (!secureOk && !connected.isCompleted) {
            tryDial("insecure", { device.createInsecureRfcommSocketToServiceRecord(uuid) }, connected)
        }
    }

    private suspend fun tryDial(
        kind: String,
        create: () -> BluetoothSocket,
        connected: CompletableDeferred<BluetoothSocket>
    ): Boolean {
        val socket = try {
            create()
        } catch (e: IOException) {
            log.info("BT", "Could not create $kind accessory socket (${e.message})")
            return false
        }
        return try {
            log.tx("BT", "Dialling the head unit's accessory service ($kind)")
            blockingIo(socket) { socket.connect() }
            if (!connected.complete(socket)) socket.close()
            true
        } catch (e: IOException) {
            socket.close()
            log.info("BT", "Dialling ($kind) failed (${e.message}); still waiting for the head unit")
            false
        }
    }

    companion object {
        private const val SERVICE_IAP2 = "Wireless iAP"
        private val EXTRA_SERVICES = listOf(
            "CarPlay" to Iap2Constants.UUID_CARPLAY_DEVICE,
            "Wireless iAP v2" to Iap2Constants.UUID_IAP2_V2_DEVICE,
        )
        private const val DIAL_DELAY_MS = 2_500L

        /** True for paired devices that advertise the CarPlay accessory service, i.e. head units. */
        fun publishesAccessoryService(device: BluetoothDevice): Boolean =
            device.uuids.orEmpty().any { it.uuid.toString().equals(Iap2Constants.UUID_IAP2_ACCESSORY, ignoreCase = true) }
    }
}
