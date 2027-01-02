package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.net.OpenConnections
import dev.carplaysender.protocol.rtsp.RtspResponse
import dev.carplaysender.protocol.iap2.TrackInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import dev.carplaysender.protocol.api.AuthMethod
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.api.NetworkBinder
import dev.carplaysender.protocol.api.SessionStage
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.crypto.AccessoryIdentity
import dev.carplaysender.protocol.crypto.ControllerIdentity
import dev.carplaysender.protocol.crypto.HapEncryptedStream
import dev.carplaysender.protocol.crypto.HapEncryptedTransport
import dev.carplaysender.protocol.crypto.HapSessionKeys
import dev.carplaysender.protocol.crypto.PairSetupSession
import dev.carplaysender.protocol.crypto.PairVerifySession
import dev.carplaysender.protocol.crypto.SessionKeys
import dev.carplaysender.protocol.crypto.Tlv8
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.iap2.Iap2Tunnel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Remembers head units this sender has paired with. */
interface PairingStore {
    fun find(deviceId: String): AccessoryIdentity?
    fun save(deviceId: String, accessory: AccessoryIdentity)
}

/** Control handle for opening/closing audio streams and sending CarPlay control commands. */
interface SessionControl {
    val info: ReceiverInfo

    /**
     * Requests a CarPlay audio stream via RTSP SETUP. Returns null if the head unit refused it.
     * When [AudioStreamRequest.wantMicrophone] is true and [onMicFrame] is supplied, binds a local
     * UDP port for the car's microphone uplink and decrypts incoming packets with the input key.
     */
    suspend fun openAudioStream(
        request: AudioStreamRequest,
        onMicFrame: ((OpenedAudioPacket) -> Unit)? = null
    ): ActiveAudioStream?

    /** Stops the stream's sockets and sends a per-stream TEARDOWN for its type. */
    suspend fun closeAudioStream(stream: ActiveAudioStream)

    /** Notifies the head unit of current screen/audio ownership and active speech/call state. */
    suspend fun sendModesChanged(
        audioEntity: Int = CarPlayAudio.ENTITY_CONTROLLER,
        audioPermanentEntity: Int = CarPlayAudio.ENTITY_CONTROLLER,
        screenEntity: Int = CarPlayAudio.ENTITY_CONTROLLER,
        screenPermanentEntity: Int = CarPlayAudio.ENTITY_CONTROLLER,
        speechMode: Int = CarPlayAudio.SPEECH_NONE,
        inCall: Boolean = false
    )

    suspend fun duckAudio(durationMs: Int, volumeDb: Double = -12.0)
    suspend fun unduckAudio(durationMs: Int)

    /** Asks the car to show its own screen. CarPlay and its sound go on. */
    suspend fun showCarScreen()

    /**
     * Says whether CarPlay has the screen now, once the car knows. Stops the video while it has not, and starts it
     * on a new stream when it has it again, for receivers with [ReceiverInfo.stopsHiddenVideo].
     */
    fun setScreenVisible(visible: Boolean) {}

    /** Starts the video on a new stream, for a car that should show CarPlay but does not. */
    fun renewScreen() {}
}

/** Supplies the picture and consumes the input of a running session. */
interface SessionDelegate {
    /** Starts producing video for [display] into [video]; called once the stream is connected. */
    suspend fun onVideoReady(display: DisplayConfig, video: VideoStream)
    /** Called once the session is active and ready to open audio streams or send control commands. */
    suspend fun onSessionReady(info: ReceiverInfo, control: SessionControl) {}
    fun onHidEvent(event: HidInputEvent)
    fun onKeyFrameRequested()
    fun onNightMode(night: Boolean)
    /** Car assistant button (requestSiri); action 1 = touched, 2 = held, so start listening, 3 = released. */
    fun onSiriRequest(action: Int) {}
    /**
     * Car requested screen or audio ownership transfer (changeModes). Must not block, because the car waits
     * for the answer: who owns what now, or null to answer with nothing.
     */
    fun onChangeModes(request: ModeChangeRequest): Modes? = null
    /** Car requested opening a specific app URL (requestUI, e.g. maps:, nowplaying:). */
    fun onRequestUi(url: String) {}
}

/** Who owns the car's screen and main sound, now and after a loan, and what the phone is doing. */
data class Modes(
    val audioEntity: Int,
    val audioPermanentEntity: Int,
    val screenEntity: Int,
    val screenPermanentEntity: Int,
    val speechMode: Int = CarPlayAudio.SPEECH_NONE,
    val inCall: Boolean = false
)

/** How this sender describes itself to head units. */
data class SenderDescription(val name: String, val deviceId: String, val osVersion: String)

/** The head unit's long-term key changed since pairing. Pairing again needs the user's decision. */
class ReceiverIdentityChangedException(val receiverName: String, cause: Throwable) :
    IOException("$receiverName no longer proves the identity it was paired with", cause)

/** What answered is not an AirPlay service, so another address may be the right one. */
class NotAReceiverException(what: String) : IOException("This is not the car's CarPlay service ($what)")

/** The head unit's AirPlay service is there but does not take a session yet. Trying again soon may work. */
class ReceiverNotReadyException(what: String, cause: Throwable) : IOException("The car is not ready for CarPlay yet ($what)", cause)

/**
 * Runs one CarPlay session against a head unit's AirPlay port: pairing, encryption, session
 * setup, then the screen stream and input until either side ends it.
 */
class CarPlaySession(
    private val network: NetworkBinder,
    private val identity: ControllerIdentity,
    private val pairings: PairingStore,
    private val sender: SenderDescription,
    private val delegate: SessionDelegate,
    private val log: ProtocolLog,
    /** For the car's own displays. */
    private val nowPlaying: StateFlow<TrackInfo?> = MutableStateFlow(null),
    private val onStage: (SessionStage) -> Unit
) {
    private val random = SecureRandom()
    /** When the keep-alive request was sent that the car has not answered yet; 0 if it answered them all. */
    @Volatile private var feedbackSentAt = 0L

    /**
     * Returns normally when the head unit ends the session; throws on failure.
     *
     * @param host numeric address; clock requests are only answered when they come from it.
     * @param expectedKey the head unit's long-term key if it is known from a trusted channel, such as
     *   the paired Bluetooth link. Without it, the first pairing is trust on first use, because all
     *   CarPlay head units share one setup code.
     * @param knownAs what to store the pairing under if the head unit does not say who it is before pairing.
     */
    suspend fun run(host: String, port: Int, expectedKey: ByteArray? = null, knownAs: String = host) {
        val control = network.openTcp(host, port)
        try {
            val rtsp = RtspClient(control, hostPort(host, port), log)
            onStage(SessionStage.RtspSetup("GET /info"))
            val preInfo = try {
                val answer = rtsp.request("GET", "/info")
                val plist = try {
                    answer.bodyAsPlist()
                } catch (e: IllegalArgumentException) {
                    throw NotAReceiverException("unreadable answer to /info")
                }
                if (plist !is PlistValue.PDict) throw NotAReceiverException(if (plist == null) "empty answer to /info" else "odd answer to /info")
                log.info("INFO", "Pre-auth: ${ReceiverInfo.summarize(plist)}")
                ReceiverInfo.parseIdentity(plist).also { log.info("INFO", "${it.name} (${it.model}, AirPlay ${it.sourceVersion})") }
            } catch (e: RtspStatusException) {
                if (e.status !in INFO_NEEDS_PAIRING) throw e
                // Nothing in this answer is needed to pair, and it is asked for again afterwards.
                log.info("INFO", "No /info before pairing (${e.status}); pairing first")
                ReceiverIdentityInfo("CarPlay receiver", knownAs, model = "", sourceVersion = "", features = 0L)
            } catch (e: NotAReceiverException) {
                throw e
            } catch (e: IOException) {
                throw ReceiverNotReadyException("no answer", e)
            }

            val keys = try {
                authenticate(rtsp, preInfo, expectedKey)
            } catch (e: RtspStatusException) {
                if (e.status != NOT_VALID_IN_THIS_STATE) throw e
                throw ReceiverNotReadyException("it answered ${e.status} to pairing", e)
            }
            rtsp.enableEncryption(HapEncryptedStream(keys.controllerToAccessoryKey, keys.accessoryToControllerKey))
            log.info("CRYPTO", "Control channel encrypted")
            // The first answer came from an unauthenticated peer; only this one may be trusted.
            val postAuthPlist = fetchDetailedInfo(rtsp, stage = "Post-auth")
            stream(host, control, rtsp, postAuthPlist, keys.sharedSecret)
        } finally {
            control.close()
        }
    }

    /**
     * Fetches encrypted GET /info. Some head units (such as BMW/Mini EntryEVO) omit `displays`
     * on a bare 0-byte GET /info; when absent we also try a qualified plist request and an
     * AirPlay-versioned header request, merging any newly returned keys into the base dictionary.
     * A receiver that answers 455 even now is asked again after the session SETUP; until then the result is empty.
     */
    private suspend fun fetchDetailedInfo(rtsp: RtspClient, stage: String): PlistValue.PDict {
        val base = try {
            rtsp.request("GET", "/info").bodyAsPlist() as? PlistValue.PDict ?: throw IllegalArgumentException("/info is not a dictionary")
        } catch (e: RtspStatusException) {
            if (e.status != NOT_VALID_IN_THIS_STATE) throw e
            log.info("INFO", "$stage: /info still refused (${e.status})")
            PlistValue.PDict(emptyMap())
        }
        log.info("INFO", "$stage: ${ReceiverInfo.summarize(base)}")
        if (ReceiverInfo.hasDisplay(base)) return base

        val merged = LinkedHashMap<String, PlistValue>(base.entries)

        val qualifierBody = PlistValue.PDict(
            mapOf(
                "qualifier" to PlistValue.PArray(
                    listOf(
                        "displays", "hidDevices", "modes", "initialModes",
                        "oemIcons", "oemIconLabel", "oemIconVisible", "viewAreas"
                    ).map(PlistValue::PString)
                )
            )
        )
        runCatching {
            rtsp.request("GET", "/info", plist = qualifierBody).bodyAsPlist() as? PlistValue.PDict
        }.onSuccess { qualified ->
            if (qualified != null) {
                log.info("INFO", "$stage (qualified): ${ReceiverInfo.summarize(qualified)}")
                merged.putAll(qualified.entries)
            }
        }.onFailure { err ->
            log.info("INFO", "$stage (qualified) failed: ${err.message}")
        }
        val afterQualified = PlistValue.PDict(merged)
        if (ReceiverInfo.hasDisplay(afterQualified)) return afterQualified

        runCatching {
            rtsp.request(
                "GET",
                "/info",
                extraHeaders = mapOf(
                    "User-Agent" to "AirPlay/366.0",
                    "X-Apple-ProtocolVersion" to "1.1",
                    "X-Apple-Client-Name" to sender.name
                )
            ).bodyAsPlist() as? PlistValue.PDict
        }.onSuccess { versioned ->
            if (versioned != null) {
                log.info("INFO", "$stage (AirPlay hdrs): ${ReceiverInfo.summarize(versioned)}")
                merged.putAll(versioned.entries)
            }
        }.onFailure { err ->
            log.info("INFO", "$stage (AirPlay hdrs) failed: ${err.message}")
        }
        return PlistValue.PDict(merged)
    }

    private suspend fun authenticate(rtsp: RtspClient, info: ReceiverIdentityInfo, expectedKey: ByteArray?): HapSessionKeys {
        val storeKey = info.deviceId.ifEmpty { info.name }
        // A key vouched for by a trusted channel replaces an older record, e.g. after a factory reset.
        val stored = pairings.find(storeKey)?.takeIf { expectedKey == null || it.ed25519PublicKey.contentEquals(expectedKey) }
        stored?.let { known ->
            for (hkp in listOf(2, 3)) {
                try {
                    pairVerify(rtsp, known, info.name, hkp)?.let { return it }
                    break
                } catch (e: RtspStatusException) {
                    if (e.status != 403 && e.status != 400) throw e
                }
            }
            log.info("PAIR", "Head unit forgot this phone; pairing again")
        }
        val (accessory, hkp) = pairSetup(rtsp)
        // Even if it forgot us, it must still be the same unit; otherwise this is a different device.
        val required = expectedKey ?: stored?.ed25519PublicKey
        if (required != null && !required.contentEquals(accessory.ed25519PublicKey)) {
            throw ReceiverIdentityChangedException(info.name, IOException("Different long-term key"))
        }
        val keys = pairVerify(rtsp, accessory, info.name, hkp) ?: throw IOException("Head unit rejected a fresh pairing")
        pairings.save(storeKey, accessory)
        return keys
    }

    private fun pairingHeaders(hkp: Int, includePd: Boolean = false): Map<String, String> = buildMap {
        put("X-Apple-HKP", hkp.toString())
        if (includePd) put("X-Apple-PD", "1")
        if (sender.name.isNotBlank()) put("X-Apple-Client-Name", sender.name)
        val rawId = sender.deviceId.replace(":", "")
        if (rawId.isNotEmpty()) put("X-Apple-Device-ID", "0x$rawId")
    }

    private suspend fun pairSetup(rtsp: RtspClient): Pair<AccessoryIdentity, Int> {
        val setup = PairSetupSession(identity)
        suspend fun step(name: String, body: ByteArray, hkp: Int): ByteArray {
            onStage(SessionStage.Pairing(AuthMethod.HAP_PAIR_VERIFY, "Pair-Setup $name"))
            return rtsp.request(
                "POST",
                "/pair-setup",
                body = body,
                contentType = RtspClient.PAIRING,
                extraHeaders = pairingHeaders(hkp)
            ).body.also { logTlv("Pair-Setup $name reply (HKP=$hkp)", it) }
        }

        // Head units differ on which X-Apple-HKP mode they accept for /pair-setup:
        // CarPlay/MFi units commonly expect HKP=2 (or 3), and reject requests without X-Apple-HKP with 403.
        data class M1Variant(val hkp: Int, val method: Int, val flags: ByteArray? = null, val label: String)
        val variants = listOf(
            M1Variant(hkp = 2, method = 0, label = "HKP=2"),
            M1Variant(hkp = 3, method = 0, label = "HKP=3"),
            M1Variant(hkp = 2, method = 1, label = "HKP=2/auth"),
            M1Variant(hkp = 4, method = 0, flags = byteArrayOf(0x10, 0x00, 0x00, 0x00), label = "HKP=4/transient")
        )
        var chosenHkp = 2
        var m2: ByteArray? = null
        var lastStatusError: RtspStatusException? = null
        for (variant in variants) {
            try {
                log.info("PAIR", "Trying Pair-Setup M1 (${variant.label})")
                m2 = step("M1", setup.buildM1(variant.method, variant.flags), variant.hkp)
                chosenHkp = variant.hkp
                break
            } catch (e: RtspStatusException) {
                lastStatusError = e
                if (e.status != 403 && e.status != 400 && e.status != 470) throw e
            }
        }
        val m2Reply = m2 ?: run {
            // Diagnostic probe: check whether the head unit accepts direct /pair-verify instead of /pair-setup.
            runCatching {
                val probe = PairVerifySession(identity.id, identity.ed25519, verifyAccessorySignature = false)
                val reply = rtsp.request(
                    "POST",
                    "/pair-verify",
                    body = probe.buildM1(),
                    contentType = RtspClient.PAIRING,
                    extraHeaders = pairingHeaders(hkp = 2, includePd = true)
                ).body
                logTlv("Direct Pair-Verify M1 probe reply", reply)
            }.onFailure { err ->
                log.info("PAIR", "Direct Pair-Verify M1 probe: ${err.message}")
            }
            throw lastStatusError!!
        }

        val m4 = step("M3", setup.processM2AndBuildM3(m2Reply), chosenHkp)
        val m6 = step("M5", setup.processM4AndBuildM5(m4), chosenHkp)
        return setup.finishM6(m6).also { log.info("PAIR", "Paired with accessory ${it.id} (HKP=$chosenHkp)") } to chosenHkp
    }

    /** Returns null if the head unit does not know this controller. */
    private suspend fun pairVerify(rtsp: RtspClient, accessory: AccessoryIdentity, name: String, hkp: Int): HapSessionKeys? {
        val verify = PairVerifySession(identity.id, identity.ed25519, true, accessory.ed25519PublicKey)
        suspend fun step(label: String, body: ByteArray): ByteArray? {
            onStage(SessionStage.Pairing(AuthMethod.HAP_PAIR_VERIFY, "Pair-Verify $label"))
            val answer = rtsp.request(
                "POST",
                "/pair-verify",
                body = body,
                contentType = RtspClient.PAIRING,
                extraHeaders = pairingHeaders(hkp, includePd = true)
            ).body
            logTlv("Pair-Verify $label reply", answer)
            return answer.takeIf { Tlv8.decode(it)[Tlv8.TAG_ERROR] == null }
        }
        val m2 = step("M1", verify.buildM1()) ?: return null
        val m3 = try {
            verify.processM2AndBuildM3(m2)
        } catch (e: IllegalArgumentException) {
            throw ReceiverIdentityChangedException(name, e)
        }
        return step("M3", m3)?.let(verify::finishM4)
    }

    private fun logTlv(label: String, body: ByteArray) {
        val summary = try {
            Tlv8.decode(body).entries.joinToString(", ") { (tag, value) ->
                val hexTag = "0x%02X".format(tag)
                when {
                    tag == Tlv8.TAG_STATE && value.size == 1 -> "state=${value[0].toInt() and 0xFF}"
                    tag == Tlv8.TAG_ERROR && value.size == 1 -> "error=${value[0].toInt() and 0xFF}"
                    tag == Tlv8.TAG_METHOD && value.size == 1 -> "method=${value[0].toInt() and 0xFF}"
                    value.size <= 4 -> "$hexTag=${value.joinToString("") { "%02X".format(it) }}"
                    else -> "$hexTag(${value.size}B)"
                }
            }
        } catch (_: IllegalArgumentException) {
            val preview = body.copyOf(minOf(body.size, 32)).joinToString(" ") { "%02X".format(it) }
            "non-TLV8 (${body.size}B): $preview"
        }
        log.rx("PAIR", "$label: $summary")
    }

    private suspend fun stream(
        host: String,
        control: ByteStreamTransport,
        rtsp: RtspClient,
        initialInfoPlist: PlistValue.PDict,
        secret: ByteArray
    ) {
        val clock = MediaClock()
        val sessionPath = "/${random.nextInt(Int.MAX_VALUE)}"
        val udp = network.openUdp()
        val transports = OpenConnections(udp, control)
        suspend fun connect(port: Int) = network.openTcp(host, port).also(transports::add)
        try {
            coroutineScope {
                val timing = TimingServer(udp, clock, host) { peer, peerPort ->
                    log.info("TIMING", "Clock sync active with $peer:$peerPort")
                }
                launch { timing.serve() }

                onStage(SessionStage.RtspSetup("SETUP session"))
                val setup = rtsp.request("SETUP", sessionPath, sessionParameters(timing.port)).bodyAsPlist() as? PlistValue.PDict
                log.info("SETUP", "Session: ${ReceiverInfo.summarize(setup)}")
                val keepAlivePort = setup?.int("keepAlivePort")?.takeIf { it in 1..65535 }?.toInt()
                if (keepAlivePort != null) {
                    val keepAliveUdp = network.openUdp().also(transports::add)
                    launch {
                        val ping = ByteArray(4)
                        log.info("KEEPALIVE", "UDP keepAlive -> $host:$keepAlivePort")
                        while (true) {
                            runCatching { keepAliveUdp.send(host, keepAlivePort, ping) }
                            delay(UDP_KEEPALIVE_MS)
                        }
                    }
                }
                try {
                    // If the receiver withheld `displays` before session SETUP, re-check now (and inspect SETUP reply).
                    var mergedInfoPlist = initialInfoPlist
                    if (!ReceiverInfo.hasDisplay(mergedInfoPlist)) {
                        if (setup != null && ReceiverInfo.hasDisplay(setup)) {
                            mergedInfoPlist = PlistValue.PDict(LinkedHashMap(mergedInfoPlist.entries).apply { putAll(setup.entries) })
                        } else {
                            val afterSetup = try {
                                fetchDetailedInfo(rtsp, stage = "Post-SETUP").entries
                            } catch (e: RtspStatusException) {
                                emptyMap()
                            } catch (e: IllegalArgumentException) { // an unreadable answer
                                emptyMap()
                            } catch (e: IOException) {
                                // A Mini accepts SETUP and hangs up while it has no Bluetooth link to this phone.
                                throw ReceiverNotReadyException("it hung up after SETUP", e)
                            }
                            mergedInfoPlist = PlistValue.PDict(LinkedHashMap(mergedInfoPlist.entries).apply { putAll(afterSetup) })
                        }
                    }
                    mergedInfoPlist.dict("modes")?.let { modes ->
                        log.info("MODES", "Head unit modes: ${formatModes(modes)}")
                    }
                    val info = if (ReceiverInfo.hasDisplay(mergedInfoPlist)) {
                        ReceiverInfo.parse(mergedInfoPlist)
                    } else {
                        log.info("INFO", "Head unit still omitted displays after SETUP; trying default 800x480@60 fallback")
                        ReceiverInfo.parseWithFallbackDisplay(mergedInfoPlist, FALLBACK_DISPLAY)
                    }
                    info.rejectedHidDevices.forEach { log.info("HID", "Unusable input device $it") }
                    log.info("INFO", "Audio formats: ${info.describeAudio()}")
                    log.info("INFO", "Audio delays: ${info.describeLatencies()}")
                    // Some cars, such as a Mini, say this only here and send setNightMode when it changes.
                    ReceiverInfo.nightMode(mergedInfoPlist)?.let { night ->
                        log.info("INFO", "Night mode: $night")
                        delegate.onNightMode(night)
                    }

                    // Head units end a session by closing or resetting these connections, in any order.
                    val ended = CompletableDeferred<String>()
                    fun CoroutineScope.untilClosed(what: String, block: suspend () -> Unit) = launch {
                        val reason = try {
                            block()
                            "closed"
                        } catch (e: IOException) {
                            e.message
                        }
                        ended.complete("$what connection: $reason")
                    }

                    val iap2Commands = Iap2CommandTransport { packet ->
                        val plist = PlistValue.PDict(
                            linkedMapOf(
                                "type" to PlistValue.PString("iAPSendMessage"),
                                "params" to PlistValue.PDict(mapOf("data" to PlistValue.PData(packet)))
                            )
                        )
                        rtsp.request("POST", "/command", plist, quiet = true)
                    }.also(transports::add)
                    launch {
                        try {
                            Iap2Tunnel(
                                iap2Commands,
                                log,
                                logTag = "IAP2-CMD",
                                deviceUuid = identity.id,
                                deviceName = sender.name,
                                nowPlaying = nowPlaying
                            ).run()
                        } catch (e: IOException) {
                            log.info("IAP2-CMD", "Closed: ${e.message}")
                        }
                    }

                    val events = EventChannel(connect(port(setup, "eventPort")), SessionKeys.eventStream(secret), { type, body ->
                        handleCommand(info, type, body, iap2Commands)
                    }, log)
                    untilClosed("Event") { events.run() }

                    onStage(SessionStage.RtspSetup("RECORD"))
                    rtsp.request("RECORD", sessionPath)

                    onStage(SessionStage.RtspSetup("SETUP screen"))
                    suspend fun openScreen(): Pair<ByteStreamTransport, ByteArray> {
                        val connectionId = random.nextLong() ushr 1
                        val streams = rtsp.request("SETUP", sessionPath, screenStream(connectionId, info.mainDisplay.uuid)).bodyAsPlist() as? PlistValue.PDict
                        log.info("SETUP", "Screen: ${ReceiverInfo.summarize(streams)}")
                        val screen = streams?.array("streams").orEmpty().filterIsInstance<PlistValue.PDict>()
                            .firstOrNull { it.int("type") == ReceiverInfo.STREAM_MAIN_SCREEN }
                        return connect(port(screen, "dataPort")) to SessionKeys.mediaOutput(secret, connectionId)
                    }
                    val (screenTransport, screenKey) = openScreen()
                    val video = VideoStream(screenTransport, screenKey, clock, delegate::onKeyFrameRequested)
                    fun sendVideo() = launch {
                        val reason = try {
                            if (video.run()) return@launch // stopped on purpose
                            "closed"
                        } catch (e: IOException) {
                            e.message
                        }
                        ended.complete("Screen connection: $reason")
                    }
                    sendVideo()
                    delegate.onVideoReady(info.mainDisplay, video)
                    val screenWish = MutableStateFlow(ScreenWish())
                    launch {
                        var running = true
                        var renewals = 0
                        // Only the latest wish counts, because the car may change its mind within milliseconds.
                        screenWish.collect { wish ->
                            val renew = wish.renewals != renewals
                            renewals = wish.renewals
                            if (wish.visible == running && !(renew && running)) return@collect
                            try {
                                // A request that is cut off would close the connection TEARDOWN still needs.
                                withContext(NonCancellable) {
                                    if (running) {
                                        video.stop()
                                        running = false
                                        try {
                                            rtsp.request("TEARDOWN", sessionPath, screenTeardown(info.mainDisplay.uuid))
                                        } catch (e: RtspStatusException) {
                                            log.info("VIDEO", "The car refused to end the video: ${e.message}")
                                        }
                                        log.info("VIDEO", if (wish.visible) "Stopped, to start over" else "Stopped, because the car shows its own screen")
                                    }
                                    if (wish.visible) {
                                        val (transport, key) = openScreen()
                                        video.restart(transport, key)
                                        running = true
                                        log.info("VIDEO", "Started on a new stream, because CarPlay has the screen")
                                    }
                                }
                                if (running) sendVideo()
                            } catch (e: IOException) {
                                ended.completeExceptionally(IOException("The video could not ${if (wish.visible) "start again" else "stop"}: ${e.message}", e))
                            }
                        }
                    }
                    val audioControl = AudioSessionControl(this, host, sessionPath, rtsp, info, secret, clock, screenWish)
                    try {
                        try {
                            audioControl.sendModesChanged(
                                audioEntity = CarPlayAudio.ENTITY_ACCESSORY,
                                audioPermanentEntity = CarPlayAudio.ENTITY_ACCESSORY,
                                screenEntity = CarPlayAudio.ENTITY_CONTROLLER,
                                screenPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER
                            )
                        } catch (e: RtspStatusException) {
                            log.info("MODES", "Initial modesChanged declined (${e.status})")
                        }
                        setupIap2Tunnel(this, host, sessionPath, rtsp, secret, ::connect)
                        delegate.onSessionReady(info, audioControl)
                        launch {
                            try {
                                monitor(rtsp, info, video)
                            } catch (e: IOException) {
                                ended.completeExceptionally(e) // an unresponsive head unit is a failure, not an ending
                            }
                        }

                        val reason = ended.await()
                        // Tells a car that hung up from one that had gone silent, as when the Wi-Fi is gone.
                        val silent = feedbackSentAt.takeIf { it != 0L }?.let { "; no answer for ${(System.nanoTime() - it) / 1_000_000} ms" }.orEmpty()
                        log.info("SESSION", "Ended by the head unit ($reason$silent)")
                    } finally {
                        log.info("VIDEO", "Stream totals: ${video.sentFrames} frames (${video.sentBytes / 1024} KB), heartbeats=${video.sentHeartbeats}, dropped=${video.droppedFrames}")
                        audioControl.closeAll()
                    }
                } finally {
                    withContext(NonCancellable) {
                        withTimeoutOrNull(TEARDOWN_MS) { runCatching { rtsp.request("TEARDOWN", sessionPath) } }
                    }
                    this@coroutineScope.coroutineContext.cancelChildren()
                    // Also unblocks a feedback request that is still waiting for its answer.
                    transports.close()
                }
            }
        } finally {
            transports.close()
        }
    }

    /** Keeps the session alive, which also detects a dead connection, and publishes stream statistics. */
    private suspend fun monitor(rtsp: RtspClient, info: ReceiverInfo, video: VideoStream): Nothing {
        var frames = 0L
        var bytes = 0L
        var loggedFirstFrames = false
        var playing = ""
        var reports = 0
        while (true) {
            val totalFrames = video.sentFrames
            val totalBytes = video.sentBytes
            if (!loggedFirstFrames && totalFrames > 0L) {
                loggedFirstFrames = true
                log.info("VIDEO", "Streaming active: $totalFrames frames (${totalBytes / 1024} KB), dropped=${video.droppedFrames}")
            }
            val fps = ((totalFrames - frames) * 1000f / FEEDBACK_MS).coerceAtLeast(0f)
            onStage(
                SessionStage.Streaming(
                    receiverName = info.name,
                    display = info.mainDisplay,
                    videoFps = fps,
                    videoBitrateKbps = ((totalBytes - bytes) * 8 / FEEDBACK_MS).toInt(),
                    droppedFrames = video.droppedFrames
                )
            )
            frames = totalFrames
            bytes = totalBytes
            delay(FEEDBACK_MS)
            // CarPlay head units (such as BMW/Mini EntryEVO with keepAliveSendStatsAsBody=true)
            // require a periodic screen-stream keepalive (opcode 5 with stats bplist, or opcode 2)
            // in addition to RTSP POST /feedback, or they drop the session after ~10 seconds.
            val intervalFps = ((video.sentFrames - frames) * 1000.0 / FEEDBACK_MS).coerceAtLeast(0.0)
            val keepAliveBody = if (info.keepAliveSendStatsAsBody) {
                BplistEncoder.encode(
                    PlistValue.PDict(
                        linkedMapOf(
                            "txUsageAvg" to PlistValue.PReal(0.0),
                            "encoderCurrentFPS" to PlistValue.PReal(intervalFps),
                            "sentFramesAvg" to PlistValue.PReal(intervalFps),
                            "queuedFramesAvg" to PlistValue.PReal(0.0),
                            "lossAvg" to PlistValue.PReal(0.0)
                        )
                    )
                )
            } else null
            video.submitHeartbeat(keepAliveBody)
            // Cancelling a request part-way would close the connection TEARDOWN still needs. The long
            // timeout rides out Wi-Fi stalls: receivers themselves wait about 20 s before giving up.
            feedbackSentAt = System.nanoTime()
            val answer = withContext(NonCancellable) { rtsp.request("POST", "/feedback", quiet = true, timeoutMs = FEEDBACK_TIMEOUT_MS) }
            feedbackSentAt = 0L
            val streams = soundStreams(answer)
            val types = streams.joinToString { "${it.int("type")}" }
            if (types != playing) {
                playing = types
                reports = SOUND_REPORTS
            }
            if (streams.isNotEmpty() && reports > 0) {
                reports--
                log.info("AUDIO", "The car reports: " + streams.joinToString { ReceiverInfo.summarize(PlistValue.PDict(it.entries - "streamConnectionID")) })
            }
        }
    }

    /**
     * The sound streams in the car's answer to `/feedback`, with how far each has played. A stream that is listed
     * may still be silent: a Mini lists speech that nobody hears.
     */
    private fun soundStreams(answer: RtspResponse): List<PlistValue.PDict> = runCatching {
        (answer.bodyAsPlist() as? PlistValue.PDict)?.array("streams").orEmpty().filterIsInstance<PlistValue.PDict>()
    }.getOrDefault(emptyList())

    private fun formatModes(modes: PlistValue.PDict): String {
        fun list(key: String) = modes.array(key).orEmpty().filterIsInstance<PlistValue.PDict>()
            .joinToString(", ", "$key=[", "]") { "{${ReceiverInfo.summarize(it)}}" }
        return "${list("resources")} ${list("appStates")}"
    }

    /** Returns the body of the answer, if the car gets one. */
    private fun handleCommand(info: ReceiverInfo, type: String, body: PlistValue.PDict, iap2Commands: Iap2CommandTransport): PlistValue.PDict? {
        when (type) {
            "iAPSendMessage" -> {
                val data = body.dict("params")?.data("data") ?: body.data("data")
                if (data != null && data.isNotEmpty()) {
                    iap2Commands.feed(data)
                } else {
                    log.rx("EVENT", "iAPSendMessage (empty) ${ReceiverInfo.summarize(body)}")
                }
            }
            "hidSendReport" -> {
                val report = body.data("hidReport") ?: return null
                info.decodeHid(body.string("uuid").orEmpty(), report).forEach(delegate::onHidEvent)
            }
            "forceKeyFrame" -> {
                log.rx("EVENT", "forceKeyFrame")
                delegate.onKeyFrameRequested()
            }
            "setNightMode" -> {
                val night = body.dict("params")?.bool("nightMode") ?: return null
                log.rx("EVENT", "setNightMode $night")
                delegate.onNightMode(night)
            }
            "requestSiri" -> {
                val action = body.dict("params")?.int("siriAction")?.toInt() ?: return null
                log.rx("EVENT", "requestSiri action=$action")
                delegate.onSiriRequest(action)
            }
            "changeModes" -> {
                val resources = body.dict("params")?.array("resources").orEmpty()
                    .filterIsInstance<PlistValue.PDict>()
                    .mapNotNull { entry ->
                        val id = entry.int("resourceID")?.toInt() ?: return@mapNotNull null
                        val transfer = entry.int("transferType")?.toInt() ?: return@mapNotNull null
                        val priority = entry.int("transferPriority")?.toInt() ?: 0
                        ResourceTransfer(id, transfer, priority)
                    }
                log.rx("EVENT", "changeModes ${body.dict("params")?.let(::formatModes)}")
                // An iPhone answers with the result. Receivers that get nothing back may not know that they were heard.
                return delegate.onChangeModes(ModeChangeRequest(resources))?.let {
                    PlistValue.PDict(linkedMapOf("status" to PlistValue.PInt(0), "params" to modesPlist(it)))
                }
            }
            "requestUI" -> {
                val url = body.dict("params")?.string("url").orEmpty()
                log.rx("EVENT", "requestUI $url")
                delegate.onRequestUi(url)
            }
            else -> log.rx("EVENT", "${type.ifEmpty { "(untyped command)" }} ${ReceiverInfo.summarize(body)}")
        }
        return null
    }

    /** Who owns what, as the phone tells it in `modesChanged` and in its answer to `changeModes`. */
    private fun modesPlist(modes: Modes) = PlistValue.PDict(
        linkedMapOf(
            "resources" to PlistValue.PArray(
                listOf(
                    PlistValue.PDict(
                        linkedMapOf(
                            "resourceID" to PlistValue.PInt(CarPlayAudio.RESOURCE_SCREEN.toLong()),
                            "entity" to PlistValue.PInt(modes.screenEntity.toLong()),
                            "permanentEntity" to PlistValue.PInt(modes.screenPermanentEntity.toLong())
                        )
                    ),
                    PlistValue.PDict(
                        linkedMapOf(
                            "resourceID" to PlistValue.PInt(CarPlayAudio.RESOURCE_AUDIO.toLong()),
                            "entity" to PlistValue.PInt(modes.audioEntity.toLong()),
                            "permanentEntity" to PlistValue.PInt(modes.audioPermanentEntity.toLong())
                        )
                    )
                )
            ),
            "appStates" to PlistValue.PArray(
                listOf(
                    PlistValue.PDict(
                        linkedMapOf(
                            "appStateID" to PlistValue.PInt(CarPlayAudio.APP_STATE_SPEECH.toLong()),
                            "entity" to PlistValue.PInt(
                                if (modes.speechMode == CarPlayAudio.SPEECH_NONE) CarPlayAudio.ENTITY_NONE.toLong()
                                else CarPlayAudio.ENTITY_CONTROLLER.toLong()
                            ),
                            "speechMode" to PlistValue.PInt(modes.speechMode.toLong())
                        )
                    ),
                    PlistValue.PDict(
                        linkedMapOf(
                            "appStateID" to PlistValue.PInt(CarPlayAudio.APP_STATE_PHONE_CALL.toLong()),
                            "entity" to PlistValue.PInt(
                                if (modes.inCall) CarPlayAudio.ENTITY_CONTROLLER.toLong()
                                else CarPlayAudio.ENTITY_NONE.toLong()
                            )
                        )
                    ),
                    PlistValue.PDict(
                        linkedMapOf(
                            "appStateID" to PlistValue.PInt(CarPlayAudio.APP_STATE_TURN_BY_TURN.toLong()),
                            "entity" to PlistValue.PInt(CarPlayAudio.ENTITY_NONE.toLong())
                        )
                    )
                )
            )
        )
    )

    private fun sessionParameters(timingPort: Int) = PlistValue.PDict(
        linkedMapOf(
            "deviceID" to PlistValue.PString(sender.deviceId),
            "macAddress" to PlistValue.PString(sender.deviceId),
            "name" to PlistValue.PString(sender.name),
            "model" to PlistValue.PString("Android"),
            "osName" to PlistValue.PString("Android"),
            "osVersion" to PlistValue.PString(sender.osVersion),
            "sourceVersion" to PlistValue.PString(PROTOCOL_VERSION),
            "sessionUUID" to PlistValue.PString(UUID.randomUUID().toString().uppercase()),
            "timingPort" to PlistValue.PInt(timingPort.toLong()),
            "features" to PlistValue.PArray(listOf(PlistValue.PString("viewAreas")))
        )
    )

    private fun screenStream(connectionId: Long, displayUuid: String) = PlistValue.PDict(
        mapOf(
            "streams" to PlistValue.PArray(
                listOf(
                    PlistValue.PDict(
                        linkedMapOf<String, PlistValue>(
                            "type" to PlistValue.PInt(ReceiverInfo.STREAM_MAIN_SCREEN),
                            "streamConnectionID" to PlistValue.PInt(connectionId)
                        ).apply {
                            if (displayUuid.isNotEmpty()) put("uuid", PlistValue.PString(displayUuid))
                        }
                    )
                )
            )
        )
    )

    private fun screenTeardown(displayUuid: String) = PlistValue.PDict(
        mapOf(
            "streams" to PlistValue.PArray(
                listOf(
                    PlistValue.PDict(
                        linkedMapOf<String, PlistValue>("type" to PlistValue.PInt(ReceiverInfo.STREAM_MAIN_SCREEN)).apply {
                            if (displayUuid.isNotEmpty()) put("uuid", PlistValue.PString(displayUuid))
                        }
                    )
                )
            )
        )
    )

    private fun iap2Stream(connectionId: Long) = PlistValue.PDict(
        mapOf(
            "streams" to PlistValue.PArray(
                listOf(
                    PlistValue.PDict(
                        linkedMapOf(
                            "type" to PlistValue.PInt(STREAM_IAP2),
                            "clientTypeUUID" to PlistValue.PString(IAP2_CLIENT_TYPE_UUID),
                            "streamConnectionID" to PlistValue.PInt(connectionId)
                        )
                    )
                )
            )
        )
    )

    /**
     * Attempts to establish the secondary iAP2-over-Wi-Fi control tunnel (stream type 130).
     * BMW/Mini NBT Evo head units require this tunnel to keep the session alive; receivers that
     * do not use it either omit type 130 or return an RTSP error, which is ignored safely.
     */
    private suspend fun setupIap2Tunnel(
        scope: CoroutineScope,
        host: String,
        sessionPath: String,
        rtsp: RtspClient,
        secret: ByteArray,
        connect: suspend (Int) -> ByteStreamTransport
    ) {
        val connectionId = random.nextLong() ushr 1
        val reply = try {
            rtsp.request("SETUP", sessionPath, iap2Stream(connectionId)).bodyAsPlist() as? PlistValue.PDict
        } catch (e: RtspStatusException) {
            log.info("IAP2-WIFI", "Head unit does not use iAP2 over Wi-Fi (${e.status})")
            return
        }
        val port = reply?.array("streams").orEmpty()
            .filterIsInstance<PlistValue.PDict>()
            .firstOrNull { it.int("type") == STREAM_IAP2 }
            ?.int("dataPort")?.takeIf { it in 1..65535 }?.toInt()
        if (port == null) {
            log.info("IAP2-WIFI", "Head unit does not use iAP2 over Wi-Fi")
            return
        }
        log.info("IAP2-WIFI", "Opening iAP2 tunnel -> TCP $host:$port")
        val tcp = connect(port)
        val encrypted = HapEncryptedTransport(
            tcp,
            HapEncryptedStream(
                writeKey = SessionKeys.mediaOutput(secret, connectionId),
                readKey = SessionKeys.mediaInput(secret, connectionId)
            )
        )
        scope.launch {
            try {
                Iap2Tunnel(encrypted, log, deviceUuid = identity.id, deviceName = sender.name, nowPlaying = nowPlaying).run()
            } catch (e: IOException) {
                log.info("IAP2-WIFI", "Tunnel closed: ${e.message}")
            }
        }
    }

    private fun audioStreamSetup(request: AudioStreamRequest, connectionId: Long, micPort: Int?): PlistValue.PDict {
        val entry = linkedMapOf<String, PlistValue>(
            "type" to PlistValue.PInt(request.type),
            "audioType" to PlistValue.PString(request.audioType),
            "audioFormat" to PlistValue.PInt(request.format.bit),
            "streamConnectionID" to PlistValue.PInt(connectionId),
            "audioLatencyMs" to PlistValue.PInt(request.audioLatencyMs.toLong())
        )
        if (request.type == CarPlayAudio.STREAM_MEDIA) {
            entry["spf"] = PlistValue.PInt(request.format.samplesPerPacket.toLong())
        }
        request.vocoderRate?.let { entry["vocoderInfo"] = PlistValue.PDict(mapOf("sampleRate" to PlistValue.PReal(it.toDouble()))) }
        if (micPort != null) {
            entry["input"] = PlistValue.PBool(true)
            entry["dataPort"] = PlistValue.PInt(micPort.toLong())
        }
        return PlistValue.PDict(mapOf("streams" to PlistValue.PArray(listOf(PlistValue.PDict(entry)))))
    }

    /** Whether video should run, and how often someone asked for a new stream. */
    private data class ScreenWish(val visible: Boolean = true, val renewals: Int = 0)

    private inner class AudioSessionControl(
        private val scope: CoroutineScope,
        private val host: String,
        private val sessionPath: String,
        private val rtsp: RtspClient,
        override val info: ReceiverInfo,
        private val secret: ByteArray,
        private val clock: MediaClock,
        private val screenWish: MutableStateFlow<ScreenWish>
    ) : SessionControl {
        private val mutex = Mutex()
        private val activeStreams = ConcurrentHashMap<Long, Pair<ActiveAudioStream, List<Job>>>()
        @Volatile private var signWholeHeader = info.signsWholeHeader
        /** Newest first. */
        private val earlierIds = ArrayDeque<Long>()

        fun closeAll() {
            for ((_, pair) in activeStreams) {
                pair.first.downlink.close()
                pair.first.uplink?.close()
                pair.second.forEach { it.cancel() }
            }
            activeStreams.clear()
        }

        override suspend fun openAudioStream(
            request: AudioStreamRequest,
            onMicFrame: ((OpenedAudioPacket) -> Unit)?
        ): ActiveAudioStream? = mutex.withLock {
            val wantMic = request.wantMicrophone && onMicFrame != null && request.type == CarPlayAudio.STREAM_MAIN
            val connectionId = random.nextLong() ushr 1
            val downlinkUdp = network.openUdp()
            val micUdp = downlinkUdp.takeIf { wantMic }
            try {
                val setupPlist = audioStreamSetup(request, connectionId, micUdp?.localPort)
                log.info("AUDIO", "SETUP type=${request.type} ${request.audioType} ${request.format.codec}@${request.format.sampleRate}Hz mic=$wantMic")
                val answer = rtsp.request("SETUP", sessionPath, setupPlist).bodyAsPlist() as? PlistValue.PDict
                val accepted = answer?.array("streams").orEmpty()
                    .filterIsInstance<PlistValue.PDict>()
                    .firstOrNull { it.int("type") == request.type }
                if (accepted == null) {
                    log.info("AUDIO", "Head unit declined audio stream type=${request.type} (${request.audioType})")
                    runCatching { downlinkUdp.close() }
                    return null
                }
                val dataPort = port(accepted, "dataPort")
                val controlPort = accepted.int("controlPort")?.takeIf { it in 1..65535 }?.toInt()
                val ssrc = random.nextInt()
                val downlink = AudioDownlinkStream(
                    transport = downlinkUdp,
                    host = host,
                    dataPort = dataPort,
                    controlPort = controlPort,
                    key = SessionKeys.mediaOutput(secret, connectionId),
                    streamType = request.type.toInt(),
                    format = request.format,
                    ssrc = ssrc,
                    clock = clock,
                    signWholeHeader = { request.type != CarPlayAudio.STREAM_MEDIA && signWholeHeader }
                )
                val uplink = if (micUdp != null && onMicFrame != null) {
                    AudioUplinkStream(
                        transport = micUdp,
                        peerHost = host,
                        opener = MicrophoneOpener(secret, connectionId, earlierIds.toList(), request.format.codec, { signWholeHeader = it }) { log.info("AUDIO", it) },
                        format = request.format,
                        log = { log.info("AUDIO", it) },
                        onFrame = onMicFrame
                    )
                } else null
                val jobs = buildList {
                    add(scope.launch { downlink.run() })
                    if (uplink != null) add(scope.launch { uplink.run() })
                }
                val active = ActiveAudioStream(request.type, request.audioType, request.format, connectionId, downlink, uplink)
                activeStreams[connectionId] = active to jobs
                earlierIds.addFirst(connectionId)
                if (earlierIds.size > EARLIER_STREAMS) earlierIds.removeLast()
                log.info("AUDIO", "Stream type=${request.type} (${request.audioType}) ready -> UDP $host:$dataPort" +
                    (uplink?.let { ", mic <- :${it.localPort}" } ?: ""))
                active
            } catch (e: Throwable) {
                runCatching { downlinkUdp.close() }
                throw e
            }
        }

        override suspend fun closeAudioStream(stream: ActiveAudioStream): Unit = mutex.withLock {
            stream.downlink.close()
            stream.uplink?.close()
            activeStreams.remove(stream.connectionId)?.second?.forEach { it.cancel() }
            val body = PlistValue.PDict(
                mapOf("streams" to PlistValue.PArray(listOf(PlistValue.PDict(mapOf("type" to PlistValue.PInt(stream.type))))))
            )
            log.info("AUDIO", "TEARDOWN type=${stream.type} (${stream.audioType})")
            withContext(NonCancellable) {
                withTimeoutOrNull(TEARDOWN_MS) { runCatching { rtsp.request("TEARDOWN", sessionPath, body) } }
            }
            Unit
        }

        override suspend fun sendModesChanged(
            audioEntity: Int,
            audioPermanentEntity: Int,
            screenEntity: Int,
            screenPermanentEntity: Int,
            speechMode: Int,
            inCall: Boolean
        ) {
            sendCommand("modesChanged", modesPlist(Modes(audioEntity, audioPermanentEntity, screenEntity, screenPermanentEntity, speechMode, inCall)))
        }

        override suspend fun duckAudio(durationMs: Int, volumeDb: Double) {
            sendCommand(
                "duckAudio",
                PlistValue.PDict(
                    linkedMapOf(
                        "durationMs" to PlistValue.PInt(durationMs.toLong()),
                        "volume" to PlistValue.PReal(volumeDb)
                    )
                )
            )
        }

        override suspend fun unduckAudio(durationMs: Int) {
            sendCommand(
                "unduckAudio",
                PlistValue.PDict(mapOf("durationMs" to PlistValue.PInt(durationMs.toLong())))
            )
        }

        override suspend fun showCarScreen() = sendCommand("requestUI", null)

        override fun setScreenVisible(visible: Boolean) {
            if (info.stopsHiddenVideo) screenWish.update { it.copy(visible = visible) }
        }

        override fun renewScreen() = screenWish.update { it.copy(renewals = it.renewals + 1) }

        private suspend fun sendCommand(type: String, params: PlistValue.PDict?) {
            val plist = PlistValue.PDict(linkedMapOf<String, PlistValue>("type" to PlistValue.PString(type)).apply { if (params != null) put("params", params) })
            val reply = rtsp.request("POST", "/command", plist)
            if (type == "modesChanged" && reply.body.isNotEmpty()) {
                runCatching { reply.bodyAsPlist() }.onSuccess { parsed ->
                    log.info("MODES", "modesChanged reply: ${ReceiverInfo.summarize(parsed)}")
                }
            }
        }
    }

    private fun port(dict: PlistValue.PDict?, key: String): Int {
        val value = dict?.int(key)
        if (value == null || value !in 1..65535) throw IOException("Head unit returned no usable $key")
        return value.toInt()
    }

    private fun hostPort(host: String, port: Int) = if (':' in host) "[${host.substringBefore('%')}]:$port" else "$host:$port"

    private companion object {
        /** AirPlay protocol level this sender follows, not a product claim. */
        const val PROTOCOL_VERSION = "980.67.2"
        const val STREAM_IAP2 = 130L
        const val NOT_VALID_IN_THIS_STATE = 455
        /** Answers to an early `/info` that may only mean "pair first". */
        val INFO_NEEDS_PAIRING = setOf(401, 403, NOT_VALID_IN_THIS_STATE, 470)
        const val IAP2_CLIENT_TYPE_UUID = "E9459FD0-BCAD-4C45-820F-1E72447EF2F2"
        const val FEEDBACK_MS = 1_000L
        const val UDP_KEEPALIVE_MS = 5_000L
        const val SOUND_REPORTS = 3
        const val FEEDBACK_TIMEOUT_MS = 20_000L
        const val TEARDOWN_MS = 1_000L
        const val EARLIER_STREAMS = 4
        val FALLBACK_DISPLAY = DisplayConfig(
            uuid = "",
            widthPixels = 800,
            heightPixels = 480,
            widthPhysicalMm = 152,
            heightPhysicalMm = 91,
            maxFps = 60
        )
    }
}
