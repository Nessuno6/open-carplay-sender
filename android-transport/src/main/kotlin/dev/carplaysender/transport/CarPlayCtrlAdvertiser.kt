package dev.carplaysender.transport

import android.annotation.SuppressLint
import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import dev.carplaysender.protocol.net.MdnsProbe
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executor

/**
 * Invitation received from a head unit over the `_carplay-ctrl._tcp` TCP control server
 * (typically `GET /ctrl-int/1/connect HTTP/1.1` with `AirPlay-Receiver-Device-ID`).
 */
data class CtrlInvitation(
    val remoteHost: String,
    val requestLine: String,
    val headers: Map<String, String>
)

/**
 * Advertises `_carplay-ctrl._tcp` on the car's Wi-Fi network (via both direct UDP mDNS
 * announcements/responses and Android NSD) and listens on a TCP server socket for the head
 * unit's `GET /ctrl-int/1/connect` invitation.
 *
 * Wireless CarPlay head units that use iAP2 `0x5702`/`0x5703` without `0x4301` (such as
 * BMW/Mini NBT Evo) wait for the phone to publish `_carplay-ctrl._tcp` with `id=<phone BT MAC>`
 * before sending the `/ctrl-int/1/connect` invitation and exposing their AirPlay RTSP server.
 */
class CarPlayCtrlAdvertiser(
    private val context: Context,
    private val network: Network?,
    private val localIpv4: Inet4Address?,
    private val gatewayHost: String?,
    private val instanceName: String,
    private val bluetoothId: String,
    private val bluetoothIdIsReal: Boolean,
    private val log: ProtocolLog,
    private val onAirPlayService: (MdnsProbe.ResolvedService) -> Unit = {}
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _invitation = MutableStateFlow<CtrlInvitation?>(null)
    val invitation: StateFlow<CtrlInvitation?> = _invitation.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var mcastSocket: MulticastSocket? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var announcementBytes: ByteArray? = null
    private var goodbyeBytes: ByteArray? = null
    private var closed = false

    val localPort: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): Int {
        val bindAddr = localIpv4 ?: InetAddress.getByName("0.0.0.0")
        val srv = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddr, 0))
            soTimeout = 500
        }
        serverSocket = srv
        val port = srv.localPort

        val cleanInstance = instanceName
            .replace(Regex("[^A-Za-z0-9 _-]"), "")
            .trim()
            .take(40)
            .ifEmpty { "CarPlaySender" }
        val hostName = "carplay-sender.local"
        val txt = linkedMapOf(
            "id" to bluetoothId,
            "srcvers" to "366.0",
            "flags" to "0x4",
            "model" to "iPhone14,2"
        )

        log.info(
            "CTRL",
            "Advertising _carplay-ctrl._tcp '$cleanInstance' on ${localIpv4?.hostAddress ?: "0.0.0.0"}:$port " +
                "(id=$bluetoothId${if (bluetoothIdIsReal) "" else " [fallback — set real BT MAC in Settings if car ignores]"})"
        )

        multicastLock = runCatching {
            context.getSystemService(WifiManager::class.java)
                ?.createMulticastLock("CarPlayCtrlAdv")
                ?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }.getOrNull()

        if (localIpv4 != null) {
            announcementBytes = MdnsProbe.encodeServiceAnnouncement(
                serviceType = SERVICE_TYPE_FQDN,
                instanceName = cleanInstance,
                hostName = hostName,
                ipv4 = localIpv4.address,
                port = port,
                txt = txt,
                ttlSeconds = 120
            )
            goodbyeBytes = MdnsProbe.encodeServiceAnnouncement(
                serviceType = SERVICE_TYPE_FQDN,
                instanceName = cleanInstance,
                hostName = hostName,
                ipv4 = localIpv4.address,
                port = port,
                txt = txt,
                ttlSeconds = 0
            )
            scope.launch { runUdpMdnsResponder(cleanInstance, hostName) }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerNsd(cleanInstance, port, txt)
        }

        scope.launch { acceptLoop(srv) }
        return port
    }

    @SuppressLint("NewApi")
    private fun registerNsd(cleanInstance: String, port: Int, txt: Map<String, String>) {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return
        val info = NsdServiceInfo().apply {
            serviceName = cleanInstance
            serviceType = "_carplay-ctrl._tcp"
            setPort(port)
            if (network != null) {
                runCatching { setNetwork(network) }
            }
            for ((k, v) in txt) {
                runCatching { setAttribute(k, v) }
            }
        }
        val ioExecutor = Dispatchers.IO.asExecutor()
        val safeExecutor = Executor { cmd -> runCatching { ioExecutor.execute(cmd) } }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                log.info("CTRL", "NSD registered ${serviceInfo.serviceType} '${serviceInfo.serviceName}' on port $port")
            }
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                log.info("CTRL", "NSD registration failed (code $errorCode); UDP mDNS responder remains active")
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsdListener = listener
        runCatching {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, safeExecutor, listener)
        }.onFailure { t ->
            log.info("CTRL", "NSD registerService unavailable: ${t.javaClass.simpleName}: ${t.message}")
            nsdListener = null
        }
    }

    private suspend fun runUdpMdnsResponder(cleanInstance: String, hostName: String) {
        val ann = announcementBytes ?: return
        val localIp = localIpv4 ?: return
        val nif = runCatching { NetworkInterface.getByInetAddress(localIp) }.getOrNull()
        val mcastAddr = runCatching { InetAddress.getByName(MdnsProbe.MDNS_MULTICAST_HOST) }.getOrNull() ?: return
        val gwAddr = gatewayHost?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }

        val sock = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(MdnsProbe.MDNS_PORT))
                runCatching { network?.bindSocket(this) }
                val group = InetSocketAddress(mcastAddr, MdnsProbe.MDNS_PORT)
                if (nif != null) {
                    runCatching { networkInterface = nif }
                    joinGroup(group, nif)
                } else {
                    @Suppress("DEPRECATION")
                    joinGroup(mcastAddr)
                }
                soTimeout = 400
            }
        } catch (t: Throwable) {
            log.info("CTRL", "UDP mDNS responder bind failed: ${t.javaClass.simpleName}: ${t.message}")
            // Still send unsolicited announcements from an ephemeral UDP socket.
            sendEphemeralAnnouncements(ann, mcastAddr, gwAddr)
            return
        }
        mcastSocket = sock

        fun blast(payload: ByteArray) {
            runCatching { sock.send(DatagramPacket(payload, payload.size, mcastAddr, MdnsProbe.MDNS_PORT)) }
            if (gwAddr != null) {
                runCatching { sock.send(DatagramPacket(payload, payload.size, gwAddr, MdnsProbe.MDNS_PORT)) }
            }
        }

        // Send rapid initial RFC 6762 announcements, then periodic keep-alive announcements.
        val announcerJob: Job = scope.launch {
            val scheduleMs = longArrayOf(0L, 350L, 1_000L, 2_000L)
            for (wait in scheduleMs) {
                if (!isActive) return@launch
                if (wait > 0L) delay(wait)
                blast(ann)
            }
            while (isActive) {
                delay(2_500L)
                blast(ann)
            }
        }

        val ownAddresses = collectLocalAddresses()
        val aggregator = MdnsProbe.Aggregator()
        val loggedSummaries = mutableSetOf<String>()
        val instanceFqdnLower = "$cleanInstance.$SERVICE_TYPE_FQDN".lowercase()
        val hostLower = hostName.lowercase()
        val buf = ByteArray(4096)

        try {
            while (scope.isActive && !closed) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(pkt)
                    val senderAddr = pkt.address ?: continue
                    val senderIp = normalizeAddress(senderAddr.hostAddress)
                    if (senderIp in ownAddresses) continue

                    val parsed = MdnsProbe.decodePacket(pkt.data, pkt.length)
                    val summary = "CTRL-MDNS $senderIp: ${parsed.summarize()}"
                    if (loggedSummaries.add(summary)) log.rx("MDNS", summary)

                    val wantsUs = parsed.questions.any { q ->
                        val n = q.name.lowercase()
                        n == SERVICE_TYPE_FQDN ||
                            n == "_services._dns-sd._udp.local" ||
                            n == instanceFqdnLower ||
                            n == hostLower ||
                            "carplay" in n
                    }
                    if (wantsUs) {
                        log.tx("CTRL", "Answering mDNS query from $senderIp for _carplay-ctrl._tcp")
                        runCatching { sock.send(DatagramPacket(ann, ann.size, senderAddr, pkt.port)) }
                        runCatching { sock.send(DatagramPacket(ann, ann.size, mcastAddr, MdnsProbe.MDNS_PORT)) }
                    }

                    if (parsed.isResponse) {
                        aggregator.add(parsed)
                        for (svc in aggregator.resolvedServices(fallbackHost = senderIp)) {
                            val lower = svc.serviceType.lowercase()
                            if (svc.host !in ownAddresses && ("_airplay._tcp" in lower || "_carplay" in lower)) {
                                onAirPlayService(svc)
                            }
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // keep listening
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    break
                }
            }
        } finally {
            announcerJob.cancel()
        }
    }

    private suspend fun sendEphemeralAnnouncements(ann: ByteArray, mcastAddr: InetAddress, gwAddr: InetAddress?) {
        val sock = try {
            DatagramSocket(InetSocketAddress(localIpv4, 0)).also { runCatching { network?.bindSocket(it) } }
        } catch (_: Throwable) {
            return
        }
        try {
            while (scope.isActive && !closed) {
                runCatching { sock.send(DatagramPacket(ann, ann.size, mcastAddr, MdnsProbe.MDNS_PORT)) }
                if (gwAddr != null) {
                    runCatching { sock.send(DatagramPacket(ann, ann.size, gwAddr, MdnsProbe.MDNS_PORT)) }
                }
                delay(1_500L)
            }
        } finally {
            runCatching { sock.close() }
        }
    }

    private suspend fun acceptLoop(srv: ServerSocket) {
        while (scope.isActive && !closed) {
            val client = try {
                srv.accept()
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                break
            }
            scope.launch { handleCtrlClient(client) }
        }
    }

    private fun handleCtrlClient(client: Socket) {
        val remoteIp = normalizeAddress(client.inetAddress?.hostAddress)
        try {
            client.soTimeout = 2_500
            val input = BufferedInputStream(client.getInputStream())
            val headerBytes = readHttpHeaderBlock(input)
            val text = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = text.split("\r\n").filter { it.isNotEmpty() }
            val requestLine = lines.firstOrNull().orEmpty()
            val headers = linkedMapOf<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
                }
            }
            val headerSummary = headers.entries.joinToString(", ") { "${it.key}=${it.value}" }
            log.rx("CTRL", "From $remoteIp: ${requestLine.ifEmpty { "(empty)" }}${if (headerSummary.isNotEmpty()) " [$headerSummary]" else ""}")

            // Acknowledge invitation per Apple CarPlay Control spec (`GET /ctrl-int/1/connect` -> 200 OK).
            val response = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nServer: AirTunes/366.0\r\n\r\n"
            client.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
            client.getOutputStream().flush()
            log.tx("CTRL", "Replied 200 OK to $remoteIp")

            if (requestLine.isNotEmpty()) {
                _invitation.value = CtrlInvitation(remoteIp, requestLine, headers)
            }
        } catch (t: Throwable) {
            log.info("CTRL", "Client $remoteIp ended: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { client.close() }
        }
    }

    private fun readHttpHeaderBlock(input: BufferedInputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var state = 0
        while (out.size() < 8192) {
            val b = input.read()
            if (b < 0) break
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 4
            }
            if (state == 4) break
        }
        return out.toByteArray()
    }

    override fun close() {
        if (closed) return
        closed = true
        goodbyeBytes?.let { bye ->
            val mcast = runCatching { InetAddress.getByName(MdnsProbe.MDNS_MULTICAST_HOST) }.getOrNull()
            if (mcast != null) {
                runCatching { mcastSocket?.send(DatagramPacket(bye, bye.size, mcast, MdnsProbe.MDNS_PORT)) }
            }
        }
        nsdListener?.let { listener ->
            runCatching {
                context.getSystemService(NsdManager::class.java)?.unregisterService(listener)
            }
            nsdListener = null
        }
        runCatching { serverSocket?.close() }
        runCatching { mcastSocket?.close() }
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        scope.cancel()
    }

    companion object {
        const val SERVICE_TYPE_FQDN = "_carplay-ctrl._tcp.local"

        internal fun collectLocalAddresses(): Set<String> = buildSet {
            val ifaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return@buildSet
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    add(normalizeAddress(addrs.nextElement().hostAddress))
                }
            }
        }

        internal fun normalizeAddress(raw: String?): String =
            raw?.substringBefore('%')?.lowercase().orEmpty()
    }
}
