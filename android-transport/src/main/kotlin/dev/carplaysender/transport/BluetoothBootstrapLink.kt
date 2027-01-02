package dev.carplaysender.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.iap2.Iap2Constants
import dev.carplaysender.protocol.net.Arrivals
import dev.carplaysender.protocol.net.BlockingStreamTransport
import dev.carplaysender.protocol.net.DialPatience
import dev.carplaysender.protocol.net.blockingIo
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the Wireless iAP + CarPlay + Wireless iAP v2 Bluetooth SDP server sockets open across
 * rapid head-unit probes and reconnects (just like an iPhone, whose SDP records stay published
 * continuously rather than vanishing when the car connects).
 *
 * BMW / Mini NBT Evo head units look for BOTH the CarPlay capability UUID
 * (`2d8d2466-e14d-451c-88bc-7301abea291a`) and the Wireless iAP UUID
 * (`00000000-deca-fade-deca-deafdecacafe`) in the phone's SDP/EIR records, and often perform a
 * quick ~250 ms probe connect before immediately opening the real iAP2 RFCOMM session.
 *
 * Requires BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class BluetoothServiceHost(
    private val adapter: BluetoothAdapter,
    private val log: ProtocolLog,
    pairingMode: Boolean
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val servers = mutableListOf<Pair<String, BluetoothServerSocket>>()
    private val arrivals = Arrivals<BluetoothSocket>()
    private val patience = DialPatience()
    @Volatile private var closed = false

    init {
        try {
            servers += SERVICE_IAP2 to adapter.listenUsingRfcommWithServiceRecord(
                SERVICE_IAP2,
                UUID.fromString(Iap2Constants.UUID_IAP2_DEVICE)
            )
            EXTRA_SERVICES.forEach { (name, uuid) ->
                runCatching {
                    adapter.listenUsingRfcommWithServiceRecord(name, UUID.fromString(uuid))
                }.onSuccess { servers += name to it }
                    .onFailure { log.info("BT", "Could not register $name SDP record: ${it.message}") }
            }
            val names = servers.joinToString(" + ") { it.first }
            val mode = if (pairingMode) "Advertising $names; waiting for a head unit to pair & connect"
            else "Advertising $names; waiting for the head unit to connect"
            log.info("BT", mode)

            servers.forEach { (name, server) ->
                scope.launch { acceptForever(name, server) }
            }
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    private suspend fun acceptForever(serviceName: String, server: BluetoothServerSocket) {
        while (!closed) {
            val socket = try {
                blockingIo(server) { server.accept() }
            } catch (_: IOException) {
                break
            }
            if (closed) {
                runCatching { socket.close() }
                break
            }
            val remote = socket.remoteDevice
            log.rx("BT", "Incoming connection on $serviceName from ${remote.name ?: remote.address}")
            arrivals.add(remote.address, socket)
        }
    }

    /** Waits for [device] to connect (or dials it when [listenOnly] is false), keeping SDP open. */
    suspend fun awaitDevice(device: BluetoothDevice, listenOnly: Boolean = false): ByteStreamTransport = coroutineScope {
        val advertised = device.uuids.orEmpty().joinToString(", ") { it.uuid.toString() }
        if (advertised.isNotEmpty()) {
            log.info("BT", "Head unit services: $advertised")
        }
        val wasPatient = patience.isPatient
        val dialDelayMs = patience.nextDelayMs()
        if (patience.isPatient && !wasPatient) {
            log.info("BT", "The car keeps hanging up without a word; calling it only every ${dialDelayMs / 1_000} s from now on, so that it can connect by itself")
        }
        val connected = CompletableDeferred<BluetoothSocket>()
        val arrived = AtomicReference<BluetoothSocket?>() // the one that the car opened, if any
        val attempts = launch {
            launch {
                val (_, socket) = arrivals.take(device.address) { log.info("BT", "Ignored a connection from $it") }
                arrived.set(socket)
                if (!connected.complete(socket)) runCatching { socket.close() }
            }
            if (!listenOnly && BluetoothBootstrapLink.publishesAccessoryService(device)) {
                launch {
                    delay(dialDelayMs)
                    dial(device, connected)
                }
            }
        }
        val socket = connected.await()
        attempts.cancel()
        log.info("BT", "Connected to the head unit")
        patience.watch(BlockingStreamTransport(socket.inputStream, socket.outputStream, socket::close), dialled = socket !== arrived.get())
    }

    /** Suspends until the device with [address] has connected again; [awaitDevice] then returns that connection. */
    suspend fun awaitReturn(address: String) = arrivals.await(address)

    /** Accepts the next connecting head unit while keeping all SDP records continuously published. */
    suspend fun awaitAny(): Pair<BluetoothDevice, ByteStreamTransport> {
        val (_, socket) = arrivals.take()
        val remote = socket.remoteDevice
        log.info("BT", "Accepted connection from ${remote.name ?: remote.address}")
        return remote to BlockingStreamTransport(socket.inputStream, socket.outputStream, socket::close)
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
            if (!connected.complete(socket)) runCatching { socket.close() }
            true
        } catch (e: IOException) {
            runCatching { socket.close() }
            log.info("BT", "Dialling ($kind) failed (${e.message}); still waiting for the head unit")
            false
        }
    }

    override fun close() {
        closed = true
        scope.cancel()
        servers.forEach { (_, s) -> runCatching { s.close() } }
        servers.clear()
        arrivals.close()
    }

    companion object {
        private const val SERVICE_IAP2 = "Wireless iAP"
        private val EXTRA_SERVICES = listOf(
            "CarPlay" to Iap2Constants.UUID_CARPLAY_DEVICE,
            "Wireless iAP v2" to Iap2Constants.UUID_IAP2_V2_DEVICE,
        )
    }
}

/**
 * Convenience wrapper for one-shot Bluetooth RFCOMM links plus device capability inspection.
 * Requires BLUETOOTH_CONNECT.
 */
@SuppressLint("MissingPermission")
class BluetoothBootstrapLink(private val adapter: BluetoothAdapter, private val log: ProtocolLog) {

    suspend fun connect(device: BluetoothDevice, listenOnly: Boolean = false): ByteStreamTransport =
        BluetoothServiceHost(adapter, log, pairingMode = false).use { it.awaitDevice(device, listenOnly) }

    suspend fun acceptAny(): Pair<BluetoothDevice, ByteStreamTransport> =
        BluetoothServiceHost(adapter, log, pairingMode = true).use { it.awaitAny() }

    companion object {
        /** True for paired devices that advertise the CarPlay accessory service, i.e. head units. */
        fun publishesAccessoryService(device: BluetoothDevice): Boolean =
            device.uuids.orEmpty().any { it.uuid.toString().equals(Iap2Constants.UUID_IAP2_ACCESSORY, ignoreCase = true) }
    }
}
