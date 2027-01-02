package dev.carplaysender.app

import dev.carplaysender.launcher.CarScreenLink
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.BitmapFactory
import dev.carplaysender.protocol.iap2.TrackInfo
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import dev.carplaysender.dashboard.DashboardDisplay
import dev.carplaysender.launcher.Assistants
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.api.DisplaySource
import dev.carplaysender.protocol.api.ProtocolLogEntry
import dev.carplaysender.protocol.api.SessionStage
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.iap2.CarPlayStartInfo
import dev.carplaysender.protocol.iap2.Iap2Bootstrap
import dev.carplaysender.protocol.net.MdnsProbe
import dev.carplaysender.protocol.session.CarPlayAudio
import dev.carplaysender.protocol.session.CarPlaySession
import dev.carplaysender.protocol.session.ModeChangeRequest
import dev.carplaysender.protocol.session.Modes
import dev.carplaysender.protocol.session.NotAReceiverException
import dev.carplaysender.protocol.session.ProtocolLog
import dev.carplaysender.protocol.session.ReceiverIdentityChangedException
import dev.carplaysender.protocol.session.ReceiverNotReadyException
import dev.carplaysender.protocol.session.ReceiverInfo
import dev.carplaysender.protocol.session.SenderDescription
import dev.carplaysender.protocol.session.SessionControl
import dev.carplaysender.protocol.session.SessionDelegate
import dev.carplaysender.protocol.session.VideoStream
import dev.carplaysender.shizuku.ICarDisplayService
import dev.carplaysender.shizuku.ICarLogSink
import dev.carplaysender.shizuku.ShizukuAccess
import dev.carplaysender.shizuku.ShizukuDisplaySource
import dev.carplaysender.shizuku.ShizukuState
import dev.carplaysender.transport.BluetoothServiceHost
import dev.carplaysender.transport.CarNetwork
import dev.carplaysender.transport.CarPlayCtrlAdvertiser
import dev.carplaysender.transport.LastConnectedVehicle
import dev.carplaysender.transport.ScreenEncoder
import dev.carplaysender.transport.SenderStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException

/** The head unit the user chose to connect to. */
sealed interface Target {
    val name: String

    data class Bluetooth(override val name: String, val address: String) : Target
    data class Lan(override val name: String, val host: String, val port: Int) : Target
    data object PairNewCar : Target {
        override val name: String = "New car (pairing)"
    }
}

/** Runs CarPlay sessions and publishes their progress. [SenderService] provides the lifetime. */
class SenderController(
    private val context: Context,
    private val shizuku: ShizukuAccess,
    private val diagnostics: DiagnosticLogStore? = null
) {
    private val store = SenderStore(context)
    private val _stage = MutableStateFlow<SessionStage>(SessionStage.Idle)
    private val nowPlaying = MutableStateFlow<TrackInfo?>(null)
    private val _log = MutableStateFlow(RecentLog(diagnostics?.loadRecentEntries().orEmpty()))
    private val _listenOnlyBluetooth = MutableStateFlow(store.listenOnlyBluetooth)
    private val _autoConnect = MutableStateFlow(store.autoConnect)
    private val _guideSeen = MutableStateFlow(store.guideSeen)
    private val _phoneBluetoothAddress = MutableStateFlow(store.phoneBluetoothAddress)
    private val _lastVehicle = MutableStateFlow(store.lastConnectedVehicle)
    val stage: StateFlow<SessionStage> = _stage.asStateFlow()
    val log: StateFlow<RecentLog> = _log.asStateFlow()
    val listenOnlyBluetooth: StateFlow<Boolean> = _listenOnlyBluetooth.asStateFlow()
    val autoConnect: StateFlow<Boolean> = _autoConnect.asStateFlow()
    val guideSeen: StateFlow<Boolean> = _guideSeen.asStateFlow()
    val phoneBluetoothAddress: StateFlow<String?> = _phoneBluetoothAddress.asStateFlow()
    val lastVehicle: StateFlow<LastConnectedVehicle?> = _lastVehicle.asStateFlow()
    val target = MutableStateFlow<Target?>(null)

    /** What the car shows right now, in words for the user; null before the picture starts. */
    val showing = MutableStateFlow<String?>(null)

    private val protocolLog = ProtocolLog { entry ->
        android.util.Log.i(TAG, "${entry.layer} ${entry.direction} ${entry.summary}")
        diagnostics?.appendEntry(entry)
        _log.update { it.add(entry, MAX_LOG) }
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Puts the privileged service's log lines into the app's own log, so that reports include them. */
    private val shizukuLog = object : ICarLogSink.Stub() {
        override fun line(timeMs: Long, text: String) {
            protocolLog.add(ProtocolLogEntry(timeMs, "SHIZUKU", ProtocolLogEntry.Direction.INTERNAL, text))
        }
    }

    /** Collects the Shizuku service's log from app startup, each time the service connects. */
    fun observeShizukuLog() {
        appScope.launch {
            shizuku.state.collect { state ->
                if (state is ShizukuState.Ready) runCatching { state.service.setLogSink(shizukuLog) }
            }
        }
    }

    /**
     * Watches Shizuku readiness from app startup so the phone's real hardware Bluetooth MAC is
     * auto-populated as soon as Shizuku is ready, even before the first car connection.
     */
    fun observeShizukuBluetoothAddress() {
        appScope.launch {
            shizuku.state.collect { state ->
                if (state is ShizukuState.Ready && store.phoneBluetoothAddress == null) {
                    val mac = runCatching {
                        SenderStore.normalizeBluetoothMac(state.service.bluetoothAddress())
                    }.getOrNull()
                    if (mac != null) {
                        store.phoneBluetoothAddress = mac
                        _phoneBluetoothAddress.value = mac
                        protocolLog.info("BT", "Auto-detected phone Bluetooth address via Shizuku: $mac")
                    }
                }
            }
        }
    }

    /** Asks Shizuku to let the app follow calls, or to take that away, as the user's setting changes. */
    fun observeCallAccess() {
        appScope.launch {
            combine(shizuku.state, CarPreferences.get(context).settings.map { it.phoneCalls }.distinctUntilChanged()) { state, wanted -> state to wanted }.collect { (state, wanted) ->
                if (state is ShizukuState.Ready && wanted != CarPhone.isAllowed(context)) runCatching { state.service.followCalls(wanted) }
            }
        }
    }

    fun clearLogs() {
        diagnostics?.clear()
        _log.update { it.cleared() }
    }

    fun setListenOnlyBluetooth(enabled: Boolean) {
        store.listenOnlyBluetooth = enabled
        _listenOnlyBluetooth.value = enabled
    }

    /** Saves or clears the phone's real hardware Bluetooth MAC address. Returns true if valid/cleared. */
    fun setPhoneBluetoothAddress(raw: String): Boolean {
        if (raw.isBlank()) {
            store.phoneBluetoothAddress = null
            _phoneBluetoothAddress.value = null
            protocolLog.info("BT", "Cleared saved phone Bluetooth address")
            return true
        }
        val normalized = SenderStore.normalizeBluetoothMac(raw) ?: return false
        store.phoneBluetoothAddress = normalized
        _phoneBluetoothAddress.value = normalized
        protocolLog.info("BT", "Saved phone Bluetooth address: $normalized")
        return true
    }

    /** Which ways into a phone call work on this phone, see `testCall` of the service. Null without Shizuku. */
    suspend fun testCall(): Int? = withContext(Dispatchers.IO) {
        // Not cancellable, because an open that is cut off here would never be closed.
        withContext(NonCancellable + Dispatchers.Main) { shizuku.open() }
        try {
            val ready = withTimeoutOrNull(5_000L) { shizuku.state.first { it is ShizukuState.Ready } as ShizukuState.Ready }
            ready?.let { runCatching { it.service.testCall() }.getOrNull() }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { shizuku.close() }
        }
    }

    /**
     * Resolves the phone's real hardware Bluetooth MAC for `_carplay-ctrl._tcp` TXT `id=`,
     * trying saved Settings value -> Settings.Secure -> Shizuku shell -> fallback `store.deviceId`.
     */
    private suspend fun resolvePhoneBluetoothAddress(): Pair<String, Boolean> {
        store.phoneBluetoothAddress?.let { return it to true }

        val fromSecure = runCatching {
            Settings.Secure.getString(context.contentResolver, "bluetooth_address")
        }.getOrNull()?.let(SenderStore::normalizeBluetoothMac)
        if (fromSecure != null) {
            store.phoneBluetoothAddress = fromSecure
            _phoneBluetoothAddress.value = fromSecure
            protocolLog.info("BT", "Detected phone Bluetooth address via system settings: $fromSecure")
            return fromSecure to true
        }

        val fromShizuku = runCatching {
            val existing = (shizuku.state.value as? ShizukuState.Ready)?.service
            val mac = if (existing != null) {
                existing.bluetoothAddress()
            } else {
                withContext(NonCancellable + Dispatchers.Main) { shizuku.open() }
                try {
                    val ready = withTimeoutOrNull(1_500L) {
                        shizuku.state.first { it is ShizukuState.Ready } as ShizukuState.Ready
                    }
                    ready?.service?.bluetoothAddress()
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) { shizuku.close() }
                }
            }
            SenderStore.normalizeBluetoothMac(mac)
        }.getOrNull()
        if (fromShizuku != null) {
            store.phoneBluetoothAddress = fromShizuku
            _phoneBluetoothAddress.value = fromShizuku
            protocolLog.info("BT", "Auto-detected phone Bluetooth address via Shizuku: $fromShizuku")
            return fromShizuku to true
        }

        return store.deviceId to false
    }

    fun forgetHeadUnits() {
        store.forgetHeadUnits()
        protocolLog.info("PAIR", "Forgot all paired head units")
    }

    fun setAutoConnect(enabled: Boolean) {
        store.autoConnect = enabled
        _autoConnect.value = enabled
    }

    fun setGuideSeen(seen: Boolean) {
        store.guideSeen = seen
        _guideSeen.value = seen
    }

    /** True if the device that just connected is a car to start CarPlay with, and nothing is running yet. */
    fun shouldAutoConnect(address: String): Boolean = store.autoConnect && target.value == null && address in store.knownCars

    fun logAutoConnect(text: String) = protocolLog.info("AUTO", text)

    private fun rememberVehicle(vehicle: LastConnectedVehicle) {
        if (vehicle.kind == LastConnectedVehicle.Kind.BLUETOOTH) store.addKnownCar(vehicle.addressOrHost)
        store.lastConnectedVehicle = vehicle
        _lastVehicle.value = vehicle
    }

    /** Connects to [target] until cancelled. Bluetooth targets keep SDP services continuously published. */
    suspend fun run(target: Target) = withContext(Dispatchers.Default) { // encryption and pairing are too heavy for the main thread
        this@SenderController.target.value = target
        _stage.value = SessionStage.Idle
        var btHost: BluetoothServiceHost? = null
        try {
            while (true) {
                var btConnectedAtMs = 0L
                try {
                    when (target) {
                        is Target.Lan -> session(
                            network = CarNetwork(context, protocolLog),
                            host = resolve(target.host),
                            port = target.port,
                            vehicle = LastConnectedVehicle(LastConnectedVehicle.Kind.LAN, target.name, target.host, target.port)
                        )
                        is Target.Bluetooth -> {
                            val host = btHost ?: openBluetoothHost(pairingMode = false).also { btHost = it }
                            bluetoothSession(target, host) { btConnectedAtMs = System.currentTimeMillis() }
                        }
                        Target.PairNewCar -> {
                            val host = btHost ?: openBluetoothHost(pairingMode = true).also { btHost = it }
                            pairNewCarSession(host) { btConnectedAtMs = System.currentTimeMillis() }
                        }
                    }
                    _stage.value = SessionStage.Idle
                } catch (e: Exception) {
                    if (e is CancellationException) currentCoroutineContext().ensureActive()
                    protocolLog.info("SESSION", "Failed: ${e.message ?: e.javaClass.simpleName}")
                    val retry = (target is Target.Bluetooth || target is Target.PairNewCar) &&
                        e !is ReceiverIdentityChangedException && e !is SecurityException
                    _stage.value = SessionStage.Error(e.message ?: e.javaClass.simpleName, recoverable = retry)
                    if (!retry) return@withContext
                    if (e is CarReturnedException) {
                        delay(QUICK_RETRY_MS)
                        continue
                    }
                    // If the head unit just closed a quick ~250 ms Bluetooth probe, immediately wait
                    // for its follow-up RFCOMM connection without sleeping 2 seconds.
                    if (btConnectedAtMs > 0L && System.currentTimeMillis() - btConnectedAtMs < QUICK_PROBE_MS) {
                        delay(QUICK_RETRY_MS)
                        continue
                    }
                }
                if (target is Target.Lan) return@withContext
                delay(RETRY_MS)
            }
        } finally {
            runCatching { btHost?.close() }
            this@SenderController.target.value = null
            if ((_stage.value as? SessionStage.Error)?.recoverable != false) _stage.value = SessionStage.Idle
        }
    }

    @SuppressLint("MissingPermission")
    private fun openBluetoothHost(pairingMode: Boolean): BluetoothServiceHost {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            ?: throw IOException("This phone has no Bluetooth")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        return BluetoothServiceHost(adapter, protocolLog, pairingMode = pairingMode)
    }

    @SuppressLint("MissingPermission") // the UI asks before offering paired devices
    private suspend fun bluetoothSession(
        target: Target.Bluetooth,
        host: BluetoothServiceHost,
        onConnected: () -> Unit
    ) {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
            ?: throw IOException("This phone has no Bluetooth")
        if (!adapter.isEnabled) throw IOException("Bluetooth is off")
        _stage.value = SessionStage.BluetoothIap2("Waiting for ${target.name}")
        val link = host.awaitDevice(
            adapter.getRemoteDevice(target.address),
            listenOnly = _listenOnlyBluetooth.value
        )
        onConnected()
        bootstrapAndSession(target.name, target.address, link, host)
    }

    @SuppressLint("MissingPermission") // the UI checks BLUETOOTH_CONNECT before starting pairing mode
    private suspend fun pairNewCarSession(host: BluetoothServiceHost, onConnected: () -> Unit) {
        _stage.value = SessionStage.BluetoothIap2("Waiting for a new car to pair")
        val (device, link) = host.awaitAny()
        onConnected()
        bootstrapAndSession(device.name ?: device.address, device.address, link, host)
    }

    private data class EndpointCandidate(
        val host: String,
        val port: Int,
        val source: String
    )

    /** The car gave up on this Bluetooth link and opened another, so the whole connection starts over. */
    private class CarReturnedException : IOException("The car opened a new Bluetooth link; starting over")

    /**
     * For when the Bluetooth link has ended. That is normal once CarPlay runs, but a car that connects
     * again before only accepts CarPlay together with the new link.
     */
    private suspend fun failWhenCarReturns(host: BluetoothServiceHost, btAddress: String): Nothing {
        host.awaitReturn(btAddress)
        // A session that is just starting may still make it.
        _stage.map { it is SessionStage.Streaming }.distinctUntilChanged().collectLatest { streaming ->
            if (!streaming) {
                delay(RETURN_GRACE_MS)
                throw CarReturnedException()
            }
        }
        awaitCancellation()
    }

    private suspend fun bootstrapAndSession(unitName: String, btAddress: String, link: ByteStreamTransport, host: BluetoothServiceHost) {
        val network = CarNetwork(context, protocolLog)
        // Ensure Shizuku is awake/rechecked across the whole Bluetooth -> Wi-Fi -> CarPlay lifecycle.
        withContext(NonCancellable + Dispatchers.Main) {
            shizuku.open()
            shizuku.recheck()
        }
        try {
            _stage.value = SessionStage.BluetoothIap2("Setting up with $unitName")
            val bootstrap = Iap2Bootstrap(link, store.identity.id, nowPlaying, deviceName(), { resolvePhoneBluetoothAddress().first }, protocolLog)
            val initial = bootstrap.negotiateWifi()
            coroutineScope {
                val service = launch {
                    // Keep the Bluetooth iAP2 link alive during Wi-Fi join so head units (BMW/Mini)
                    // do not abort CarPlay and any late 0x4301 CarPlayStartSession is received.
                    try {
                        bootstrap.keepAlive()
                    } catch (e: IOException) {
                        protocolLog.info("IAP2", "Bluetooth link ended: ${e.message}")
                    }
                }
                val returned = launch {
                    service.join() // while this link works, another one does not matter
                    failWhenCarReturns(host, btAddress)
                }
                // Wait briefly for an immediate 0x4301 WITHOUT cancelling the Bluetooth socket read.
                val earlyStart = withTimeoutOrNull(EARLY_START_SESSION_MS) {
                    bootstrap.startSession.filterNotNull().first()
                }
                val wifi = earlyStart?.mergeWifi(initial.wifi) ?: initial.wifi
                if (wifi.ssid.isEmpty()) throw IOException("Head unit sent no Wi-Fi network name")

                _stage.value = SessionStage.WifiHandoff(wifi.ssid)
                network.connectToCarAp(wifi)

                val (btMac, btMacIsReal) = resolvePhoneBluetoothAddress()
                val vehicle = LastConnectedVehicle(LastConnectedVehicle.Kind.BLUETOOTH, unitName, btAddress)
                connectOverCarWifi(network, bootstrap, vehicle, btMac, btMacIsReal)
                returned.cancel()
                service.cancel()
            }
        } finally {
            withContext(NonCancellable) {
                link.close()
                network.release()
                withContext(Dispatchers.Main) { shizuku.close() }
            }
        }
    }

    /**
     * Resolves the head unit's AirPlay/CarPlay RTSP host & port over the already-joined Wi-Fi
     * (via iAP2 `0x4301`, CarNetwork mDNS discovery, and gateway fallback ports) and retries
     * transient `ECONNREFUSED` while the head unit finishes starting its RTSP server.
     */
    private suspend fun connectOverCarWifi(
        network: CarNetwork,
        bootstrap: Iap2Bootstrap,
        vehicle: LastConnectedVehicle,
        phoneBtMac: String,
        phoneBtMacIsReal: Boolean
    ) {
        val joined = _stage.value
        val passiveAirPlay = java.util.concurrent.CopyOnWriteArrayList<MdnsProbe.ResolvedService>()
        val ctrlAdvertiser: CarPlayCtrlAdvertiser? = runCatching {
            network.startCarPlayCtrlAdvertiser(
                instanceName = deviceName(),
                bluetoothId = phoneBtMac,
                bluetoothIdIsReal = phoneBtMacIsReal,
                onAirPlayService = { svc ->
                    if (passiveAirPlay.none { it.host == svc.host && it.port == svc.port }) {
                        passiveAirPlay += svc
                        protocolLog.rx("MDNS", "CTRL-MDNS AirPlay: '${svc.instanceName}' -> ${svc.host}:${svc.port}")
                    }
                }
            )
        }.onFailure { t ->
            protocolLog.info("CTRL", "Could not start _carplay-ctrl._tcp advertiser: ${t.javaClass.simpleName}: ${t.message}")
        }.getOrNull()

        try {
            var mdnsServices = if (bootstrap.startSession.value?.hosts?.isNotEmpty() == true) {
                emptyList()
            } else {
                network.discoverServices(MDNS_INITIAL_MS)
            }

            var lastError: IOException? = null
            val deadline = System.currentTimeMillis() + WIFI_CONNECT_WINDOW_MS
            var scannedExtraPorts = false
            var scannedAfterInvitation = false
            var extraOpenPorts = emptyList<Int>()
            var lastHandledInvitation: dev.carplaysender.transport.CtrlInvitation? = null

            while (true) {
                val startInfo = bootstrap.startSession.value
                val invitation = ctrlAdvertiser?.invitation?.value
                if (invitation != null && invitation != lastHandledInvitation) {
                    lastHandledInvitation = invitation
                    protocolLog.info("CTRL", "Head unit ${invitation.remoteHost} sent invitation; probing AirPlay immediately")
                    val fresh = network.discoverServices(1_500L)
                    if (fresh.isNotEmpty()) mdnsServices = fresh
                    if (!scannedAfterInvitation) {
                        scannedAfterInvitation = true
                        val open = network.probeOpenTcpPorts(invitation.remoteHost, EXTRA_SCAN_PORTS)
                        protocolLog.info("WIFI", "Post-invite port scan on ${invitation.remoteHost} -> open=${if (open.isEmpty()) "none" else open.joinToString(",")}")
                        if (open.isNotEmpty()) extraOpenPorts = open
                    }
                }

                val combinedMdns = (mdnsServices + passiveAirPlay).filter { it.takesSessions }.distinctBy { "${it.serviceType}|${it.host}:${it.port}" }
                val candidates = buildCandidates(startInfo, combinedMdns, invitation?.remoteHost ?: network.gatewayHost, network.localHost(), extraOpenPorts)
                if (candidates.isEmpty()) throw IOException("Head unit sent no usable address")

                for (candidate in candidates) {
                    protocolLog.info("SESSION", "Connecting to ${candidate.host}:${candidate.port} (${candidate.source})")
                    _stage.value = joined // an earlier address may have got further, which would pass for this one's progress
                    try {
                        session(
                            network = network,
                            host = candidate.host,
                            port = candidate.port,
                            expectedKey = startInfo?.publicKey,
                            vehicle = vehicle
                        )
                        return
                    } catch (e: ReceiverNotReadyException) {
                        lastError = e
                        protocolLog.info("SESSION", "${candidate.host}:${candidate.port}: ${e.message}")
                        break // this is the right address, so other ports are no use
                    } catch (e: NotAReceiverException) {
                        lastError = e
                        protocolLog.info("SESSION", "${candidate.host}:${candidate.port}: ${e.message}; trying the next address")
                    } catch (e: ConnectException) {
                        lastError = e
                        protocolLog.info("SESSION", "${candidate.host}:${candidate.port} refused (${e.message})")
                    } catch (e: SocketTimeoutException) {
                        if (_stage.value !is SessionStage.WifiHandoff) throw e
                        lastError = e
                        protocolLog.info("SESSION", "${candidate.host}:${candidate.port} timed out")
                    }
                }

                // If standard ports refused and mDNS found nothing, scan common CarPlay/AirPlay/OEM ports once.
                val gw = invitation?.remoteHost ?: network.gatewayHost
                if (!scannedExtraPorts && gw != null && combinedMdns.isEmpty() && bootstrap.startSession.value == null) {
                    scannedExtraPorts = true
                    val open = network.probeOpenTcpPorts(gw, EXTRA_SCAN_PORTS)
                    protocolLog.info("WIFI", "Port scan on $gw -> open=${if (open.isEmpty()) "none" else open.joinToString(",")}")
                    extraOpenPorts = open
                    if (open.isNotEmpty()) continue
                }

                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) {
                    throw lastError ?: IOException("Could not reach CarPlay service on the head unit's Wi-Fi")
                }
                if (combinedMdns.isEmpty() && bootstrap.startSession.value == null) {
                    val waitMs = minOf(MDNS_RETRY_MS, remaining)
                    if (ctrlAdvertiser != null && lastHandledInvitation == null) {
                        withTimeoutOrNull(waitMs) {
                            ctrlAdvertiser.invitation.filterNotNull().first()
                        }
                    } else {
                        mdnsServices = network.discoverServices(waitMs)
                    }
                } else {
                    delay(minOf(WIFI_RETRY_DELAY_MS, remaining))
                }
            }
        } finally {
            runCatching { ctrlAdvertiser?.close() }
        }
    }

    private fun buildCandidates(
        startInfo: CarPlayStartInfo?,
        mdnsServices: List<MdnsProbe.ResolvedService>,
        gatewayHost: String?,
        localHost: String?,
        extraOpenPorts: List<Int>
    ): List<EndpointCandidate> {
        val out = mutableListOf<EndpointCandidate>()
        val seen = mutableSetOf<String>()
        fun add(host: String?, port: Int, source: String) {
            val clean = host?.takeIf { it.isNotBlank() && ':' !in it && it != localHost } ?: return
            if (port !in 1..65535) return
            if (seen.add("$clean:$port")) out += EndpointCandidate(clean, port, source)
        }

        // 1. Authoritative iAP2 0x4301 CarPlayStartSession
        if (startInfo != null) {
            val offered = startInfo.hosts.filter { ':' !in it }
            val preferred = gatewayHost?.takeIf { offered.isEmpty() || it in offered } ?: offered.firstOrNull()
            add(preferred, startInfo.port, "iAP2 0x4301")
            for (h in offered) add(h, startInfo.port, "iAP2 0x4301")
        }

        // 2. Discovered CarPlay/AirPlay mDNS services ONLY (never arbitrary local services)
        val sortedMdns = mdnsServices
            .filter { it.takesSessions }
            .sortedBy { svc ->
                if ("_airplay._tcp" in svc.serviceType.lowercase()) 0 else 1
            }
        for (svc in sortedMdns) {
            add(svc.host, svc.port, "mDNS ${svc.serviceType}")
        }

        // 3. Open ports discovered via scan on gateway
        if (gatewayHost != null) {
            for (p in extraOpenPorts) add(gatewayHost, p, "gateway port scan")
        }

        // 4. Gateway fallbacks (standard AirPlay/CarPlay RTSP ports)
        if (gatewayHost != null) {
            add(gatewayHost, 7000, "gateway default")
            add(gatewayHost, 5000, "gateway alt 5000")
            add(gatewayHost, 7001, "gateway alt 7001")
        }
        return out
    }

    private suspend fun resolve(host: String): String = withContext(Dispatchers.IO) {
        InetAddress.getByName(host).hostAddress ?: throw IOException("No address for $host")
    }

    private suspend fun session(
        network: CarNetwork,
        host: String,
        port: Int,
        expectedKey: ByteArray? = null,
        vehicle: LastConnectedVehicle? = null
    ) {
        val screen = Screen(vehicle)
        val sender = SenderDescription(deviceName(), store.deviceId, Build.VERSION.RELEASE)
        try {
            coroutineScope {
                val watch = launch { screen.failure.await() }
                val follow = launch { screen.followShizuku() }
                CarPlaySession(network, store.identity, store, sender, screen, protocolLog, nowPlaying) { _stage.value = it }
                    .run(host, port, expectedKey, knownAs = vehicle?.addressOrHost ?: host)
                watch.cancel()
                follow.cancel()
            }
        } finally {
            withContext(NonCancellable) { screen.close() }
        }
    }

    /** The car sends this picture, so it may have any size. It is shown about as large as an app's icon. */
    private fun decodeCarIcon(data: ByteArray): android.graphics.Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        val largest = maxOf(options.outWidth, options.outHeight)
        if (largest <= 0) return null
        options.inSampleSize = (largest / 512).coerceAtLeast(1)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(data, 0, data.size, options)
    }

    private fun deviceName(): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL

    /**
     * Feeds one session's encoder. Shows real apps while Shizuku is available and our own
     * dashboard while it is not, switching in either direction without interrupting the video.
     */
    private inner class Screen(private val vehicle: LastConnectedVehicle?) : SessionDelegate {
        val failure = CompletableDeferred<Nothing>()
        private val display = CompletableDeferred<DisplayConfig>()
        private val mutex = Mutex()
        private var closed = false
        private var appsService: ICarDisplayService? = null
        @Volatile private var audio: CarAudioController? = null
        @Volatile private var music: MusicWatch? = null
        @Volatile private var encoder: ScreenEncoder? = null
        @Volatile private var source: DisplaySource? = null
        @Volatile private var carLink: CarScreenLink? = null
        @Volatile private var showCarScreen: (suspend () -> Unit)? = null
        /** Null until the car says so. */
        @Volatile private var carNight: Boolean? = null
        @Volatile private var night =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

        override suspend fun onVideoReady(display: DisplayConfig, video: VideoStream) {
            val encoder = ScreenEncoder(display, video) { failure.completeExceptionally(IOException("Video encoder failed", it)) }
            this.encoder = encoder
            protocolLog.info("VIDEO", "Encoding ${encoder.size} for a ${display.widthPixels}x${display.heightPixels} display")
            this.display.complete(display)
        }

        override suspend fun onSessionReady(info: ReceiverInfo, control: SessionControl): Unit = mutex.withLock {
            if (closed) return@withLock
            vehicle?.let { v ->
                val resolvedName = if (v.kind == LastConnectedVehicle.Kind.LAN && v.name == v.addressOrHost && info.name.isNotBlank()) {
                    info.name
                } else {
                    v.name
                }
                rememberVehicle(v.copy(name = resolvedName, connectedAtMs = System.currentTimeMillis()))
            }
            val listener = { Assistants.choose(Assistants.installed(context), CarPreferences.get(context).settings.value.assistant)?.listener }
            val preferences = CarPreferences.get(context).settings
            val controller = CarAudioController(
                context, control, listener, { preferences.value.assistantHearsCar }, { preferences.value.notificationSounds }, { preferences.value.phoneCalls }
            ) { protocolLog.info("AUDIO", it) }
            audio = controller
            music = MusicWatch(context, nowPlaying) { protocolLog.info("MUSIC", it) }
            appsService?.let { controller.setService(it) }
            carLink = CarScreenLink(info.carLabel ?: "Car", info.carIcon?.let(::decodeCarIcon)?.asImageBitmap())
            showCarScreen = {
                try {
                    control.showCarScreen()
                    protocolLog.info("SCREEN", "Asked the car to show its own screen")
                } catch (e: IOException) {
                    protocolLog.info("SCREEN", "The car did not show its own screen: ${e.message}")
                }
            }
            (source as? AppsCarScreen)?.setCar(carLink, showCarScreen)
            Unit
        }

        suspend fun followShizuku() {
            // Not cancellable, because an open that is cut off here would never be closed.
            withContext(NonCancellable + Dispatchers.Main) {
                shizuku.open()
                shizuku.recheck()
            }
            try {
                val config = display.await()
                shizuku.state.collectLatest { state ->
                    // Starting or restarting the service takes a moment; do not flash the dashboard meanwhile.
                    if (state == ShizukuState.Connecting) delay(CONNECTING_MS)
                    if (state !is ShizukuState.Ready) {
                        protocolLog.info("SHIZUKU", "State: ${state::class.simpleName}")
                    }
                    withContext(NonCancellable) { mutex.withLock { show(config, (state as? ShizukuState.Ready)?.service) } }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { shizuku.close() }
            }
        }

        private suspend fun show(config: DisplayConfig, service: ICarDisplayService?) {
            val encoder = encoder ?: return
            if (closed || source != null && service == appsService) return
            source?.stop()
            source = null
            appsService = service
            if (service != null) {
                try {
                    val height = encoder.size.height
                    // The short side, or everything would be huge on a tall screen.
                    val density = ShizukuDisplaySource.densityFor(minOf(encoder.size.width, height), CarPreferences.get(context).settings.value.baseDpi)
                    val apps = AppsCarScreen(
                        context = context,
                        service = service,
                        surface = encoder.surface,
                        log = { protocolLog.info("APPS", it) },
                        carNight = carNight,
                        onAssistantStarted = { audio?.prepareAssistantAudio() },
                        onTrack = { nowPlaying.value = it }
                    )
                    apps.start(config.copy(widthPixels = encoder.size.width, heightPixels = height, densityDpi = density))
                    source = apps
                    carNight?.let(apps::setCarNight) // it may have changed meanwhile
                    apps.setCar(carLink, showCarScreen)
                    audio?.setService(service)
                    showing.value = "Launcher and apps"
                    protocolLog.info("SCREEN", "Showing the launcher")
                    encoder.requestKeyFrame()
                    return
                } catch (e: Exception) {
                    protocolLog.info("SCREEN", "The launcher failed (${e.message}); using the dashboard")
                }
            }
            audio?.setService(null)
            val name = target.value?.name ?: "Head unit"
            source = DashboardDisplay(context, encoder.surface, encoder.size.width, encoder.size.height, name, night, CarPreferences.get(context).settings.value.style).also { it.start(config) }
            (source as? DashboardDisplay)?.setNight(night) // it may have changed meanwhile
            showing.value = "Dashboard, because Shizuku isn't available"
            protocolLog.info("SCREEN", "Showing the dashboard")
            encoder.requestKeyFrame()
        }

        override fun onHidEvent(event: HidInputEvent) {
            music?.onCarInput(event)
            source?.onHidEvent(event)
        }

        override fun onKeyFrameRequested() { encoder?.requestKeyFrame() }

        override fun onNightMode(night: Boolean) {
            this.night = night
            carNight = night
            (source as? DashboardDisplay)?.setNight(night)
            (source as? AppsCarScreen)?.setCarNight(night)
        }

        override fun onSiriRequest(action: Int) {
            if (action == CarPlayAudio.SIRI_BUTTON_DOWN) {
                val apps = source as? AppsCarScreen
                if (apps != null) apps.talkToAssistant() else audio?.startAssistantAudio()
            }
        }

        override fun onRequestUi(url: String) {
            audio?.onScreenWanted(openedApp = url.isNotEmpty())
            encoder?.restartPicture()
            if (url.isNotEmpty()) (source as? AppsCarScreen)?.openForCar(url)
        }

        override fun onChangeModes(request: ModeChangeRequest): Modes? = audio?.onChangeModes(request)

        suspend fun close() = mutex.withLock {
            closed = true
            music?.close()
            music = null
            audio?.close()
            audio = null
            source?.stop()
            encoder?.close()
            showing.value = null
        }
    }

    private companion object {
        const val TAG = "CarPlaySender"
        const val MAX_LOG = 400
        const val RETRY_MS = 2_000L
        const val QUICK_PROBE_MS = 1_500L
        const val QUICK_RETRY_MS = 50L
        const val RETURN_GRACE_MS = 1_500L
        const val CONNECTING_MS = 3_000L
        const val EARLY_START_SESSION_MS = 1_500L
        const val MDNS_INITIAL_MS = 2_000L
        const val MDNS_RETRY_MS = 1_500L
        const val WIFI_CONNECT_WINDOW_MS = 25_000L
        const val WIFI_RETRY_DELAY_MS = 1_200L
        val EXTRA_SCAN_PORTS = listOf(
            7000, 5000, 7001, 7100, 47000,
            49152, 49153, 49154, 49155, 49156,
            50000, 50001, 59824, 62078, 554, 8000, 8080
        )
    }
}
