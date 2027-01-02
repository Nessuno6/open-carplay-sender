package dev.carplaysender.transport

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.DatagramTransport
import dev.carplaysender.protocol.api.NetworkBinder
import dev.carplaysender.protocol.api.WifiCredentials
import dev.carplaysender.protocol.net.BlockingStreamTransport
import dev.carplaysender.protocol.net.MdnsProbe
import dev.carplaysender.protocol.net.UdpTransport
import dev.carplaysender.protocol.net.blockingIo
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Joins the head unit's own Wi-Fi without giving up the phone's normal connection, and opens
 * sockets on it. Before [connectToCarAp], sockets use the phone's current network.
 *
 * Wi-Fi Direct groups are joined through the P2P framework, which needs no system prompt; other
 * access points go through a network request, for which Android asks the user to confirm.
 */
class CarNetwork(private val context: Context, private val log: ProtocolLog) : NetworkBinder {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var network: Network? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var androidAuto: AndroidAutoWatch? = null
    /** This phone's address in the Wi-Fi Direct group; binding to it keeps sockets off other networks. */
    private var groupAddress: InetAddress? = null
    private var p2p: Pair<WifiP2pManager, WifiP2pManager.Channel>? = null

    /** The head unit's address on the joined network, when the system knows it. */
    var gatewayHost: String? = null
        private set

    override suspend fun connectToCarAp(credentials: WifiCredentials) {
        release()
        if (credentials.ssid.matches(P2P_SSID)) {
            try {
                joinGroup(credentials)
            } catch (e: IOException) {
                // Some BMW/Mini head units broadcast a normal WPA2 AP whose SSID starts with DIRECT-.
                log.info("WIFI", "Wi-Fi Direct did not connect (${e.message}); trying standard Wi-Fi hotspot")
                release()
                requestAccessPoint(credentials)
            }
        } else {
            requestAccessPoint(credentials)
        }
        androidAuto = AndroidAutoWatch(context) { log.info("WIFI", it) }.also { log.info("WIFI", "Android Auto: ${it.describe()}") }
        log.info("WIFI", "Joined ${credentials.ssid} (local ${localCarIpv4()?.hostAddress ?: "?"}, gateway ${gatewayHost ?: "unknown"})")
    }

    /** This phone's IPv4 address on the joined head-unit Wi-Fi network, if known. */
    fun localHost(): String? = localCarIpv4()?.hostAddress

    /**
     * Starts advertising `_carplay-ctrl._tcp` on the joined car Wi-Fi network and listening for
     * the head unit's `GET /ctrl-int/1/connect` invitation. Close the returned handle when done.
     */
    fun startCarPlayCtrlAdvertiser(
        instanceName: String,
        bluetoothId: String,
        bluetoothIdIsReal: Boolean,
        onAirPlayService: (MdnsProbe.ResolvedService) -> Unit = {}
    ): CarPlayCtrlAdvertiser = CarPlayCtrlAdvertiser(
        context = context,
        network = network,
        localIpv4 = localCarIpv4(),
        gatewayHost = gatewayHost,
        instanceName = instanceName,
        bluetoothId = bluetoothId,
        bluetoothIdIsReal = bluetoothIdIsReal,
        log = log,
        onAirPlayService = onAirPlayService
    ).also { it.start() }

    /**
     * Quick parallel probe of candidate TCP ports on [host] when mDNS and default ports did not
     * answer, to discover non-standard CarPlay/AirPlay ports on OEM head units.
     */
    suspend fun probeOpenTcpPorts(host: String, ports: List<Int>, timeoutMs: Int = 500): List<Int> =
        withContext(Dispatchers.IO) {
            val open = CopyOnWriteArrayList<Int>()
            coroutineScope {
                for (port in ports) {
                    launch {
                        val sock = network?.socketFactory?.createSocket() ?: Socket()
                        try {
                            groupAddress?.let { sock.bind(InetSocketAddress(it, 0)) }
                            sock.connect(InetSocketAddress(host, port), timeoutMs)
                            open += port
                        } catch (_: Throwable) {
                            // refused or timed out
                        } finally {
                            runCatching { sock.close() }
                        }
                    }
                }
            }
            open.sorted()
        }

    /**
     * Discovers AirPlay / CarPlay services on the joined head-unit Wi-Fi network using both
     * direct UDP mDNS queries bound to this network (unicast to gateway + multicast 224.0.0.251)
     * and Android 14+ network-scoped [NsdManager] discovery.
     */
    suspend fun discoverServices(timeoutMs: Long = MDNS_TIMEOUT_MS): List<MdnsProbe.ResolvedService> =
        withContext(Dispatchers.IO) {
            val found = CopyOnWriteArrayList<MdnsProbe.ResolvedService>()
            val firstCarPlay = CompletableDeferred<Unit>()
            val seenKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

            val localIp = localCarIpv4()?.hostAddress

            fun record(service: MdnsProbe.ResolvedService, via: String) {
                // Ignore services advertised by this phone itself (e.g. _adb._tcp, _notifsync._tcp).
                if (localIp != null && service.host == localIp) return
                val key = "${service.serviceType.lowercase()}|${service.host}:${service.port}"
                if (seenKeys.add(key)) {
                    found += service
                    val txtHint = service.txt.entries.take(3).joinToString(",") { "${it.key}=${it.value}" }
                    val suffix = if (txtHint.isNotEmpty()) " [$txtHint]" else ""
                    log.rx("MDNS", "$via: ${service.serviceType} '${service.instanceName}' -> ${service.host}:${service.port}$suffix")
                    if (service.takesSessions) firstCarPlay.complete(Unit)
                }
            }

            val multicastLock = runCatching {
                context.getSystemService(WifiManager::class.java)
                    ?.createMulticastLock("CarPlayMdns")
                    ?.apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }.getOrNull()

            try {
                log.info("MDNS", "Probing ${gatewayHost ?: "network"} for AirPlay / CarPlay services")
                withTimeoutOrNull(timeoutMs) {
                    coroutineScope {
                        val udpJob = launch { probeUdpMdns(timeoutMs, ::record) }
                        val mcastJob = launch { probeMulticastMdns(timeoutMs, ::record) }
                        val nsdJob = launch {
                            val net = network
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && net != null) {
                                probeNsdOnNetwork(net, ::record)
                            }
                        }
                        // Wait for first CarPlay/AirPlay hit, then give 450 ms for companion records.
                        firstCarPlay.await()
                        delay(450)
                        udpJob.cancel()
                        mcastJob.cancel()
                        nsdJob.cancel()
                    }
                }
            } finally {
                runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
            }

            if (found.isEmpty()) {
                log.info("MDNS", "No mDNS services answered within ${timeoutMs}ms")
            }
            found.toList()
        }

    private suspend fun probeUdpMdns(
        timeoutMs: Long,
        onService: (MdnsProbe.ResolvedService, String) -> Unit
    ) {
        val socket = try {
            DatagramSocket(InetSocketAddress(groupAddress, 0))
        } catch (t: Throwable) {
            log.info("MDNS", "UDP probe socket failed: ${t.javaClass.simpleName}: ${t.message}")
            return
        }
        var rxPackets = 0
        try {
            runCatching { network?.bindSocket(socket) }
            socket.soTimeout = 350

            val targets = buildList {
                gatewayHost?.let { gw ->
                    runCatching { InetAddress.getByName(gw) }.getOrNull()?.let { add(it) }
                }
                runCatching { InetAddress.getByName(MdnsProbe.MDNS_MULTICAST_HOST) }.getOrNull()?.let { add(it) }
            }

            fun sendQuery(payload: ByteArray) {
                for (addr in targets) {
                    runCatching { socket.send(DatagramPacket(payload, payload.size, addr, MdnsProbe.MDNS_PORT)) }
                }
            }

            val ptrQu = MdnsProbe.encodePtrQuery(MdnsProbe.CARPLAY_SERVICE_TYPES, unicastResponse = true)
            val ptrQm = MdnsProbe.encodePtrQuery(MdnsProbe.CARPLAY_SERVICE_TYPES, unicastResponse = false)
            sendQuery(ptrQu)
            sendQuery(ptrQm)

            val aggregator = MdnsProbe.Aggregator()
            val queriedInstances = mutableSetOf<String>()
            val queriedHosts = mutableSetOf<String>()
            val queriedExtraTypes = mutableSetOf<String>()
            val buffer = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            var lastResend = System.currentTimeMillis()

            val ownAddresses = CarPlayCtrlAdvertiser.collectLocalAddresses()
            val loggedSummaries = mutableSetOf<String>()
            while (kotlin.coroutines.coroutineContext.isActive && System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val senderIp = CarPlayCtrlAdvertiser.normalizeAddress(packet.address?.hostAddress)
                    if (senderIp in ownAddresses) continue
                    rxPackets++
                    val parsed = MdnsProbe.decodePacket(packet.data, packet.length)
                    val summary = "UDP $senderIp: ${parsed.summarize()}"
                    if (loggedSummaries.add(summary)) log.rx("MDNS", summary)
                    val needSrv = aggregator.add(parsed)
                    for (inst in needSrv) {
                        if (queriedInstances.add(inst.lowercase())) {
                            sendQuery(MdnsProbe.encodeInstanceQuery(inst, unicastResponse = true))
                        }
                    }
                    for (extraType in aggregator.discoveredServiceTypes()) {
                        val lower = extraType.lowercase()
                        if (queriedExtraTypes.add(lower) && ("airplay" in lower || "carplay" in lower || "raop" in lower)) {
                            sendQuery(MdnsProbe.encodePtrQuery(listOf(extraType), unicastResponse = true))
                        }
                    }
                    for (hostFqdn in aggregator.unresolvedHosts()) {
                        if (queriedHosts.add(hostFqdn.lowercase())) {
                            sendQuery(MdnsProbe.encodeHostQuery(hostFqdn, unicastResponse = true))
                        }
                    }
                    for (svc in aggregator.resolvedServices(fallbackHost = senderIp ?: gatewayHost)) {
                        onService(svc, "UDP")
                    }
                } catch (_: SocketTimeoutException) {
                    val now = System.currentTimeMillis()
                    if (now - lastResend >= 1_200L) {
                        sendQuery(ptrQu)
                        lastResend = now
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    break
                }
            }
            if (rxPackets > 0 && aggregator.resolvedServices(fallbackHost = gatewayHost).isEmpty()) {
                log.info("MDNS", "UDP received $rxPackets packets, service types: ${aggregator.discoveredServiceTypes()}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            log.info("MDNS", "UDP probe error: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    /** Listens on 224.0.0.251:5353 on the car Wi-Fi interface for multicast-only mDNS replies. */
    private suspend fun probeMulticastMdns(
        timeoutMs: Long,
        onService: (MdnsProbe.ResolvedService, String) -> Unit
    ) {
        val localIp = localCarIpv4()
        val nif = localIp?.let { runCatching { NetworkInterface.getByInetAddress(it) }.getOrNull() }
        val socket = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(MdnsProbe.MDNS_PORT))
                runCatching { network?.bindSocket(this) }
                val group = InetSocketAddress(InetAddress.getByName(MdnsProbe.MDNS_MULTICAST_HOST), MdnsProbe.MDNS_PORT)
                if (nif != null) {
                    runCatching { networkInterface = nif }
                    joinGroup(group, nif)
                } else {
                    @Suppress("DEPRECATION")
                    joinGroup(InetAddress.getByName(MdnsProbe.MDNS_MULTICAST_HOST))
                }
                soTimeout = 350
            }
        } catch (t: Throwable) {
            log.info("MDNS", "Multicast 5353 listener unavailable: ${t.javaClass.simpleName}: ${t.message}")
            return
        }
        var rxPackets = 0
        try {
            val mcastAddr = InetAddress.getByName(MdnsProbe.MDNS_MULTICAST_HOST)
            val ptrQm = MdnsProbe.encodePtrQuery(MdnsProbe.CARPLAY_SERVICE_TYPES, unicastResponse = false)
            runCatching { socket.send(DatagramPacket(ptrQm, ptrQm.size, mcastAddr, MdnsProbe.MDNS_PORT)) }

            val aggregator = MdnsProbe.Aggregator()
            val queriedInstances = mutableSetOf<String>()
            val buffer = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            val ownAddresses = CarPlayCtrlAdvertiser.collectLocalAddresses()
            val loggedSummaries = mutableSetOf<String>()
            while (kotlin.coroutines.coroutineContext.isActive && System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    val senderIp = CarPlayCtrlAdvertiser.normalizeAddress(packet.address?.hostAddress)
                    if (senderIp in ownAddresses) continue
                    rxPackets++
                    val parsed = MdnsProbe.decodePacket(packet.data, packet.length)
                    val summary = "MCAST $senderIp: ${parsed.summarize()}"
                    if (loggedSummaries.add(summary)) log.rx("MDNS", summary)
                    if (!parsed.isResponse) continue
                    val needSrv = aggregator.add(parsed)
                    for (inst in needSrv) {
                        if (queriedInstances.add(inst.lowercase())) {
                            val q = MdnsProbe.encodeInstanceQuery(inst, unicastResponse = false)
                            runCatching { socket.send(DatagramPacket(q, q.size, mcastAddr, MdnsProbe.MDNS_PORT)) }
                        }
                    }
                    for (svc in aggregator.resolvedServices(fallbackHost = senderIp ?: gatewayHost)) {
                        onService(svc, "MCAST")
                    }
                } catch (_: SocketTimeoutException) {
                    // keep looping until deadline
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    break
                }
            }
            if (rxPackets > 0 && aggregator.resolvedServices(fallbackHost = gatewayHost).isEmpty()) {
                log.info("MDNS", "Multicast received $rxPackets packets, types=${aggregator.discoveredServiceTypes()}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            log.info("MDNS", "Multicast probe error: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun localCarIpv4(): Inet4Address? {
        val net = network
        if (net != null) {
            val fromProps = connectivity.getLinkProperties(net)?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.firstOrNull { !it.isLoopbackAddress }
            if (fromProps != null) return fromProps
        }
        return (groupAddress as? Inet4Address)
            ?: gatewayHost?.let { gw -> runCatching { InetAddress.getByName(gw) }.getOrNull() }
                ?.let { localAddressNextTo(it) as? Inet4Address }
    }

    @SuppressLint("NewApi")
    private suspend fun probeNsdOnNetwork(
        net: Network,
        onService: (MdnsProbe.ResolvedService, String) -> Unit
    ) {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return
        // Use a non-terminating executor: NsdManager's ConnectivityThread delivers late
        // onDiscoveryStopped callbacks after stopServiceDiscovery(), which throws
        // RejectedExecutionException if backed by a shut-down private ThreadPoolExecutor.
        val ioExecutor = Dispatchers.IO.asExecutor()
        val safeExecutor = Executor { command ->
            runCatching { ioExecutor.execute(command) }
        }
        val discoveryListeners = CopyOnWriteArrayList<NsdManager.DiscoveryListener>()
        val infoCallbacks = CopyOnWriteArrayList<NsdManager.ServiceInfoCallback>()
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val types = listOf("_airplay._tcp", "_carplay-ctrl._tcp")
                for (type in types) {
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onDiscoveryStarted(regType: String) = Unit
                        override fun onDiscoveryStopped(serviceType: String) = Unit
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                            log.info("MDNS", "NSD start failed for $serviceType (code $errorCode)")
                        }
                        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                            log.rx("MDNS", "NSD found ${serviceInfo.serviceType} '${serviceInfo.serviceName}'")
                            val cb = object : NsdManager.ServiceInfoCallback {
                                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                                override fun onServiceLost() = Unit
                                override fun onServiceInfoCallbackUnregistered() = Unit
                                override fun onServiceUpdated(info: NsdServiceInfo) {
                                    val host = info.hostAddresses
                                        .firstOrNull { it is Inet4Address }?.hostAddress
                                        ?: info.hostAddresses.firstOrNull()?.hostAddress
                                        ?: gatewayHost
                                        ?: return
                                    if (info.port !in 1..65535) return
                                    val attrs = info.attributes.mapValues { (_, v) -> v?.decodeToString().orEmpty() }
                                    onService(
                                        MdnsProbe.ResolvedService(
                                            serviceType = "$type.local",
                                            instanceName = info.serviceName,
                                            host = host,
                                            port = info.port,
                                            txt = attrs
                                        ),
                                        "NSD"
                                    )
                                }
                            }
                            infoCallbacks += cb
                            runCatching { nsd.registerServiceInfoCallback(serviceInfo, safeExecutor, cb) }
                        }
                    }
                    discoveryListeners += listener
                    runCatching {
                        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, net, safeExecutor, listener)
                    }.onFailure { t ->
                        log.info("MDNS", "NSD $type unavailable: ${t.javaClass.simpleName}: ${t.message}")
                    }
                }
                cont.invokeOnCancellation {
                    infoCallbacks.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
                    discoveryListeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            log.info("MDNS", "NSD probe error: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            infoCallbacks.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
            discoveryListeners.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun joinGroup(credentials: WifiCredentials) {
        val manager = context.getSystemService(WifiP2pManager::class.java) ?: throw IOException("This phone has no Wi-Fi Direct")
        val channel = manager.initialize(context, context.mainLooper, null) ?: throw IOException("Wi-Fi Direct is unavailable")
        if (connectionInfo(manager, channel)?.groupFormed == true) {
            // Android keeps a group alive when the app that joined it is killed. Only that leftover is ours to remove.
            val existing = suspendCancellableCoroutine<WifiP2pGroup?> { cont ->
                manager.requestGroupInfo(channel) { if (cont.isActive) cont.resume(it) }
            }
            if (existing?.networkName != credentials.ssid) {
                channel.close()
                throw IOException("Another Wi-Fi Direct connection is active on this phone")
            }
            log.info("WIFI", "Leaving the group of an earlier session")
            leaveGroup(manager, channel)
            withTimeoutOrNull(5_000) { while (connectionInfo(manager, channel)?.groupFormed == true) delay(100) }
        }
        p2p = manager to channel
        val config = WifiP2pConfig.Builder().setNetworkName(credentials.ssid).setPassphrase(credentials.passphrase).build()
        val failure = suspendCancellableCoroutine<Int?> { cont ->
            manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { if (cont.isActive) cont.resume(null) }
                override fun onFailure(reason: Int) { if (cont.isActive) cont.resume(reason) }
            })
        }
        if (failure != null) throw IOException("Wi-Fi Direct refused to connect (reason $failure)")
        val info = withTimeoutOrNull(JOIN_TIMEOUT_MS) {
            var info: WifiP2pInfo?
            while (true) {
                info = connectionInfo(manager, channel)
                if (info?.groupFormed == true && info.groupOwnerAddress != null) break
                delay(250)
            }
            info
        } ?: throw IOException("The head unit's Wi-Fi Direct group did not answer")
        if (info.isGroupOwner) throw IOException("Wi-Fi Direct made this phone the group owner")
        gatewayHost = info.groupOwnerAddress.hostAddress
        // The group forms before its interface is usable. Connecting too early goes out through another network.
        groupAddress = withTimeoutOrNull(ADDRESS_TIMEOUT_MS) {
            var address = localAddressNextTo(info.groupOwnerAddress)
            while (address == null) {
                delay(100)
                address = localAddressNextTo(info.groupOwnerAddress)
            }
            address
        } ?: throw IOException("The head unit's Wi-Fi Direct group assigned no address")
    }

    /** The local address on the same subnet as [peer], if an interface has one. */
    private fun localAddressNextTo(peer: InetAddress): InetAddress? =
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { it.interfaceAddresses }
            .firstOrNull { it.address is Inet4Address && samePrefix(it.address.address, peer.address, it.networkPrefixLength.toInt()) }
            ?.address

    private fun samePrefix(a: ByteArray, b: ByteArray, bits: Int): Boolean =
        a.size == b.size && bits > 0 && (0 until bits).all { (a[it / 8].toInt() xor b[it / 8].toInt()) and (0x80 shr it % 8) == 0 }

    private suspend fun connectionInfo(manager: WifiP2pManager, channel: WifiP2pManager.Channel): WifiP2pInfo? =
        suspendCancellableCoroutine { cont ->
            manager.requestConnectionInfo(channel) { if (cont.isActive) cont.resume(it) }
        }

    private suspend fun requestAccessPoint(credentials: WifiCredentials) {
        try {
            requestAccessPointOnce(credentials, hidden = false, includeBssid = !credentials.bssid.isNullOrBlank())
        } catch (firstError: IOException) {
            // Retry with directed hidden-SSID scan and without BSSID pinning: some BMW/Mini
            // head units hide their hotspot SSID or report a base WLAN MAC instead of the AP BSSID.
            log.info("WIFI", "Retrying head unit Wi-Fi with hidden-SSID probe")
            unregisterNetworkCallback()
            try {
                requestAccessPointOnce(credentials, hidden = true, includeBssid = false)
            } catch (_: IOException) {
                throw firstError
            }
        }
    }

    private suspend fun requestAccessPointOnce(
        credentials: WifiCredentials,
        hidden: Boolean,
        includeBssid: Boolean
    ) {
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(credentials.ssid)
            .setIsHiddenSsid(hidden)
            .apply { if (credentials.passphrase.isNotEmpty()) setWpa2Passphrase(credentials.passphrase) }
            .apply {
                if (includeBssid) {
                    credentials.bssid?.let { raw ->
                        runCatching { MacAddress.fromString(raw) }.getOrNull()?.let(::setBssid)
                    }
                }
            }
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val available = CompletableDeferred<Network>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            @Volatile private var joinedAt = 0L
            @Volatile private var signal = "unknown"

            override fun onAvailable(network: Network) {
                joinedAt = System.nanoTime()
                available.complete(network)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val wifi = capabilities.transportInfo as? android.net.wifi.WifiInfo
                signal = "${capabilities.signalStrength} dBm" + (wifi?.let { ", ${it.frequency} MHz, ${it.linkSpeed} Mbps" } ?: "")
            }

            /** Who let go is not said, but a good signal until the end speaks against bad reception. */
            override fun onLost(network: Network) = log.info(
                "WIFI", "The phone lost the car's Wi-Fi after ${(System.nanoTime() - joinedAt) / 1_000_000_000} s " +
                    "(last signal $signal, Android Auto: ${androidAuto?.describe()})"
            )

            override fun onUnavailable() { available.completeExceptionally(IOException("Joining the head unit's Wi-Fi was declined or failed")) }
        }
        networkCallback = callback
        log.info("WIFI", "Android will ask to join ${credentials.ssid}${if (hidden) " (hidden probe)" else ""}")
        connectivity.requestNetwork(request, callback, PROMPT_TIMEOUT_MS)
        network = available.await().also { joined ->
            gatewayHost = extractGatewayHost(connectivity.getLinkProperties(joined))
        }
    }

    private fun unregisterNetworkCallback() {
        networkCallback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        networkCallback = null
        network = null
    }

    private fun extractGatewayHost(props: LinkProperties?): String? {
        if (props == null) return null
        props.dhcpServerAddress?.hostAddress?.let { return it }
        props.routes
            .firstOrNull { route ->
                val gw = route.gateway
                gw is Inet4Address && !gw.isAnyLocalAddress && !gw.isLoopbackAddress
            }
            ?.gateway?.hostAddress?.let { return it }
        return props.dnsServers.firstOrNull { it is Inet4Address }?.hostAddress
    }

    override suspend fun openTcp(host: String, port: Int): ByteStreamTransport {
        val socket = network?.socketFactory?.createSocket() ?: Socket()
        try {
            blockingIo(socket) {
                groupAddress?.let { socket.bind(InetSocketAddress(it, 0)) }
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            }
            socket.tcpNoDelay = true
            return BlockingStreamTransport(socket)
        } catch (e: Throwable) {
            socket.close()
            if (network != null && "EPERM" in e.message.orEmpty()) throw IOException(blockedReason(), e)
            throw e
        }
    }

    /** Android refuses sockets on a network it gave to this app. A VPN that apps may not bypass is the likely reason. */
    private fun blockedReason(): String {
        val vpn = connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        log.info("WIFI", "Android blocked the connection to the car's Wi-Fi (EPERM), VPN active: $vpn")
        return if (vpn) "Your VPN blocks the connection to the car. Turn it off, or exclude DriveBeam in the VPN app."
        else "Android blocked the connection to the car's Wi-Fi. If you use a VPN or a firewall app, turn it off and try again."
    }

    override suspend fun openUdp(bindPort: Int): DatagramTransport =
        UdpTransport(DatagramSocket(InetSocketAddress(groupAddress, bindPort)).also { network?.bindSocket(it) })

    override suspend fun release() {
        androidAuto?.close()
        androidAuto = null
        unregisterNetworkCallback()
        gatewayHost = null
        groupAddress = null
        p2p?.let { (manager, channel) ->
            leaveGroup(manager, channel)
            channel.close()
        }
        p2p = null
    }

    private suspend fun leaveGroup(manager: WifiP2pManager, channel: WifiP2pManager.Channel) = suspendCancellableCoroutine { cont ->
        val done = object : WifiP2pManager.ActionListener {
            override fun onSuccess() { if (cont.isActive) cont.resume(Unit) }
            override fun onFailure(reason: Int) { if (cont.isActive) cont.resume(Unit) }
        }
        // removeGroup leaves a formed group; before that, only the attempt can be cancelled.
        manager.requestConnectionInfo(channel) {
            if (it?.groupFormed == true) manager.removeGroup(channel, done) else manager.cancelConnect(channel, done)
        }
    }

    private companion object {
        val P2P_SSID = Regex("DIRECT-[a-zA-Z0-9]{2}.*")
        const val JOIN_TIMEOUT_MS = 15_000L
        const val ADDRESS_TIMEOUT_MS = 10_000L
        const val PROMPT_TIMEOUT_MS = 60_000
        const val CONNECT_TIMEOUT_MS = 10_000
        const val MDNS_TIMEOUT_MS = 3_500L
    }
}
