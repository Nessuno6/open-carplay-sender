package dev.carplaysender.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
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
 * Opens the iAP2 RFCOMM link with one paired head unit, or advertises the CarPlay service to any
 * head unit during initial pairing. Head units normally dial the phone, so this listens first;
 * unless [listenOnly] is set, it also dials units that publish the accessory service after a short
 * head-start for the car.
 *
 * Requires BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class BluetoothBootstrapLink(private val adapter: BluetoothAdapter, private val log: ProtocolLog) {

    suspend fun connect(device: BluetoothDevice, listenOnly: Boolean = false): ByteStreamTransport = coroutineScope {
        val connected = CompletableDeferred<BluetoothSocket>()
        val attempts = launch {
            launch { listen(device, connected) }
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
     * Publishes the CarPlay iAP2 device RFCOMM service and accepts the first connecting head unit.
     * Used while the phone is discoverable so a new car sees the CarPlay service during pairing.
     */
    suspend fun acceptAny(): Pair<BluetoothDevice, ByteStreamTransport> {
        val server = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, UUID.fromString(Iap2Constants.UUID_IAP2_DEVICE))
        log.info("BT", "Advertising CarPlay service; waiting for a head unit to connect")
        return try {
            val socket = blockingIo(server) { server.accept() }
            val remote = socket.remoteDevice
            log.info("BT", "Accepted connection from ${remote.name ?: remote.address}")
            remote to BlockingStreamTransport(socket.inputStream, socket.outputStream, socket::close)
        } finally {
            server.close()
        }
    }

    private suspend fun listen(device: BluetoothDevice, connected: CompletableDeferred<BluetoothSocket>) {
        val server = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, UUID.fromString(Iap2Constants.UUID_IAP2_DEVICE))
        log.info("BT", "Waiting for the head unit to connect")
        try {
            while (true) {
                val socket = blockingIo(server) { server.accept() }
                if (socket.remoteDevice.address == device.address) {
                    if (!connected.complete(socket)) socket.close()
                    return
                }
                log.info("BT", "Refused a device that is not the selected head unit")
                socket.close()
            }
        } finally {
            server.close()
        }
    }

    private suspend fun dial(device: BluetoothDevice, connected: CompletableDeferred<BluetoothSocket>) {
        val socket = device.createRfcommSocketToServiceRecord(UUID.fromString(Iap2Constants.UUID_IAP2_ACCESSORY))
        try {
            log.tx("BT", "Dialling the head unit's accessory service")
            blockingIo(socket) { socket.connect() }
            if (!connected.complete(socket)) socket.close()
        } catch (e: IOException) {
            socket.close()
            log.info("BT", "Dialling failed (${e.message}); still waiting for the head unit")
        }
    }

    companion object {
        private const val SERVICE_NAME = "Wireless iAP"
        private const val DIAL_DELAY_MS = 2_500L

        /** True for paired devices that advertise the CarPlay accessory service, i.e. head units. */
        fun publishesAccessoryService(device: BluetoothDevice): Boolean =
            device.uuids.orEmpty().any { it.uuid.toString() == Iap2Constants.UUID_IAP2_ACCESSORY }
    }
}
