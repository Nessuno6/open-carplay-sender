package dev.carplaysender.protocol.iap2

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.WifiCredentials
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.util.UUID

/** Where the head unit wants the AirPlay session opened. */
class CarPlayEndpoint(
    val accessoryName: String,
    val wifi: WifiCredentials,
    val hosts: List<String>,
    val port: Int,
    /** Long-term Ed25519 key the AirPlay side must prove, or null if the head unit sent none. */
    val publicKey: ByteArray? = null
)

/** Wi-Fi AP credentials from iAP2 `0x5703`, or from `0x4301` for cars that send only that. */
data class InitialWifiSetup(
    val accessoryName: String,
    val wifi: WifiCredentials
)

/** Endpoint details delivered by iAP2 `0x4301` (`CarPlayStartSession`). */
class CarPlayStartInfo(
    val ssidOverride: String?,
    val passphraseOverride: String?,
    val hosts: List<String>,
    val port: Int,
    val publicKey: ByteArray?,
    val channel: Int? = null
) {
    fun mergeWifi(base: WifiCredentials): WifiCredentials = base.copy(
        ssid = ssidOverride?.takeIf { it.isNotEmpty() } ?: base.ssid,
        passphrase = passphraseOverride?.takeIf { it.isNotEmpty() } ?: base.passphrase,
        channel = base.channel ?: channel
    )
}

/**
 * The phone's side of the wireless CarPlay bootstrap over Bluetooth: identification,
 * authentication, then the exchange that yields the head unit's Wi-Fi and AirPlay address.
 *
 * The accessory's certificate and signature are requested, as head units expect, but accepted
 * without checking them against Apple's authority: this proves no Apple licensing.
 */
class Iap2Bootstrap(
    transport: ByteStreamTransport,
    private val startSessionTimeoutMs: Long = START_SESSION_TIMEOUT_MS,
    private val deviceUuid: String = UUID.randomUUID().toString().uppercase(),
    nowPlaying: StateFlow<TrackInfo?> = MutableStateFlow(null),
    private val deviceName: String? = null,
    private val wifiRequestRepeatMs: Long = WIFI_REQUEST_REPEAT_MS,
    /** This phone's Bluetooth address, the one it also announces on the car's Wi-Fi. */
    private val bluetoothAddress: suspend () -> String? = { null },
    private val log: ProtocolLog
) {
    constructor(transport: ByteStreamTransport, log: ProtocolLog) : this(transport, START_SESSION_TIMEOUT_MS, log = log)
    constructor(
        transport: ByteStreamTransport, deviceUuid: String, nowPlaying: StateFlow<TrackInfo?>, deviceName: String? = null,
        bluetoothAddress: suspend () -> String? = { null }, log: ProtocolLog
    ) : this(transport, START_SESSION_TIMEOUT_MS, deviceUuid, nowPlaying, deviceName, bluetoothAddress = bluetoothAddress, log = log)

    private val link = Iap2DeviceLink(transport, log)
    private val songs = NowPlayingUpdates(nowPlaying, log, "IAP2")
    private var takesSongs = false
    private val _startSession = MutableStateFlow<CarPlayStartInfo?>(null)

    /** Latest `0x4301` (`CarPlayStartSession`) received during [negotiateWifi] or [keepAlive], if any. */
    val startSession: StateFlow<CarPlayStartInfo?> = _startSession.asStateFlow()

    /**
     * Completes iAP2 link setup, identification, authentication, Wi-Fi config (`0x5702`/`0x5703`),
     * and CarPlay availability (`0x4E0D`, `0x4300`) WITHOUT blocking on `0x4301` or cancelling any
     * socket read. A `0x4301` that arrives instead of `0x5703` is used if it has the Wi-Fi details. Call [keepAlive] immediately afterward so the Bluetooth iAP2 link stays alive
     * while joining Wi-Fi and any `0x4301` is captured in [startSession].
     */
    suspend fun negotiateWifi(): InitialWifiSetup = withTimeoutOrNull(TIMEOUT_MS) {
        link.open()
        log.info("IAP2", "Link established")

        send(Iap2Constants.MSG_START_IDENTIFICATION)
        val ident = await(Iap2Constants.MSG_IDENTIFICATION_INFO)
        val name = ident.param(0)?.asUtf8String() ?: "CarPlay accessory"
        fun parseMsgIds(paramId: Int): Set<Int> = ident.param(paramId)?.data?.let { d ->
            buildSet {
                for (i in 0 until d.size - 1 step 2) {
                    add(((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF))
                }
            }
        }.orEmpty()
        fun formatMsgIds(ids: Set<Int>): String =
            if (ids.isEmpty()) "none" else ids.joinToString(",") { "0x%04X".format(it) }
        val sentByAcc = parseMsgIds(6)
        val rxFromDev = parseMsgIds(7)
        takesSongs = rxFromDev.isEmpty() || Iap2Constants.MSG_NOW_PLAYING_UPDATE in rxFromDev
        send(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        log.info("IAP2", "Identified $name [sentByAcc=${formatMsgIds(sentByAcc)} | rxFromDev=${formatMsgIds(rxFromDev)}]")

        send(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        val certificate = await(Iap2Constants.MSG_AUTH_CERT).param(0)?.data ?: ByteArray(0)
        val challenge = ByteArray(challengeSize(certificate)).also(SecureRandom()::nextBytes)
        send(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE, Iap2Param(0, challenge))
        await(Iap2Constants.MSG_AUTH_RESPONSE)
        send(Iap2Constants.MSG_AUTH_SUCCEEDED)

        // BMW/Mini NBT Evo declares 0x4E0C (DeviceUUIDUpdate) and 0x4E0D (WirelessCarPlayUpdate)
        // in rxFromDev and uses them to bind the Bluetooth iAP2 identity to the Wi-Fi CarPlay session.
        if (rxFromDev.isEmpty() || Iap2Constants.MSG_DEVICE_UUID_UPDATE in rxFromDev) {
            send(Iap2Constants.MSG_DEVICE_UUID_UPDATE, Iap2Param(0, deviceUuid.toByteArray(Charsets.UTF_8) + 0))
        }
        if (Iap2Constants.MSG_DEVICE_INFO_UPDATE in rxFromDev && !deviceName.isNullOrEmpty()) {
            send(Iap2Constants.MSG_DEVICE_INFO_UPDATE, Iap2Param(0, deviceName.toByteArray(Charsets.UTF_8) + 0))
        }

        send(Iap2Constants.MSG_REQUEST_ACCESSORY_WIFI_CONFIG)
        send(Iap2Constants.MSG_WIRELESS_CARPLAY_UPDATE, Iap2Param(0, byteArrayOf(1)))
        // Two adapters that list this switched their Wi-Fi off 12 seconds after 0x4E0D, every time. They never got it.
        if (Iap2Constants.MSG_TRANSPORT_IDENTIFIER in rxFromDev) {
            bluetoothAddress()?.let { send(Iap2Constants.MSG_TRANSPORT_IDENTIFIER, Iap2Param(0, it.toByteArray(Charsets.UTF_8) + 0)) }
        }
        // Cars that list 0x4301 but not 0x5703 differ: a BYD Sealion 7 answers 0x5702 all the same, an
        // XPeng G6 does not and may be waiting for 0x4300. So these get both, and the first answer counts.
        val startsSession = Iap2Constants.MSG_CARPLAY_START_SESSION in sentByAcc && Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG !in sentByAcc
        if (startsSession) sendAvailability()
        val wifiMsg = awaitWifiConfig(repeat = rxFromDev.isEmpty() || Iap2Constants.MSG_REQUEST_ACCESSORY_WIFI_CONFIG in rxFromDev)
            ?: return@withTimeoutOrNull InitialWifiSetup(name, _startSession.value!!.mergeWifi(WifiCredentials(ssid = "", passphrase = "")))
        val wifi = wifiConfig(wifiMsg)
        val sec = wifiMsg.param(Iap2Constants.WIFI_CONFIG_PARAM_SECURITY_TYPE)?.asUnsigned()
        log.info(
            "IAP2",
            "Wi-Fi config: ssid='${wifi.ssid}' ch=${wifi.channel ?: "?"} bssid=${wifi.bssid ?: "none"} sec=${sec ?: "?"} passLen=${wifi.passphrase.length}"
        )

        if (!startsSession && (rxFromDev.isEmpty() || Iap2Constants.MSG_CARPLAY_AVAILABILITY in rxFromDev)) {
            sendAvailability()
        }
        InitialWifiSetup(accessoryName = name, wifi = wifi)
    } ?: throw IOException("Head unit did not complete the Bluetooth setup in time")

    private suspend fun sendAvailability() {
        val wireless = Iap2ControlMessage.encodeParams(listOf(Iap2Param(0, byteArrayOf(1))))
        send(Iap2Constants.MSG_CARPLAY_AVAILABILITY, Iap2Param(1, wireless))
    }

    /**
     * Waits for `0x5703`, or returns null once a `0x4301` with the Wi-Fi details is in [startSession]. An iPhone announces wireless CarPlay before it asks for the Wi-Fi details,
     * so a car may drop our first `0x5702`, which goes out before `0x4E0D`. Asking again helps then.
     * @param repeat whether to ask again, which is only for cars that list `0x5702`
     */
    private suspend fun awaitWifiConfig(repeat: Boolean): Iap2ControlMessage? = coroutineScope {
        val asking = launch {
            while (repeat) {
                delay(wifiRequestRepeatMs)
                link.awaitRoom()
                // Cancelling a write would close the link.
                withContext(NonCancellable) { send(Iap2Constants.MSG_REQUEST_ACCESSORY_WIFI_CONFIG) }
            }
        }
        var answer: Iap2ControlMessage
        do {
            answer = await(Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG, Iap2Constants.MSG_CARPLAY_START_SESSION)
            val done = answer.messageId == Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG || !onStartSession(answer).ssidOverride.isNullOrEmpty()
        } while (!done)
        asking.cancel()
        answer.takeIf { it.messageId == Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG }
    }

    suspend fun negotiate(): CarPlayEndpoint {
        val initial = negotiateWifi()
        // BMW/Mini NBT Evo units send 0x5703 with Wi-Fi AP credentials and may not send 0x4301
        // before Wi-Fi joins. Callers that want to keep the Bluetooth link alive should use
        // negotiateWifi() + keepAlive() instead of timing out a blocking read here.
        val info = _startSession.value
            ?: withTimeoutOrNull(startSessionTimeoutMs) { onStartSession(await(Iap2Constants.MSG_CARPLAY_START_SESSION)) }

        return if (info == null) {
            if (initial.wifi.ssid.isEmpty()) throw IOException("Head unit sent no Wi-Fi network name")
            log.info("IAP2", "No 0x4301 received; continuing with Wi-Fi '${initial.wifi.ssid}' on port $DEFAULT_AIRPLAY_PORT")
            CarPlayEndpoint(
                accessoryName = initial.accessoryName,
                wifi = initial.wifi,
                hosts = emptyList(),
                port = DEFAULT_AIRPLAY_PORT,
                publicKey = null
            )
        } else {
            val wifi = info.mergeWifi(initial.wifi)
            if (wifi.ssid.isEmpty()) throw IOException("Head unit sent no Wi-Fi network name")
            CarPlayEndpoint(
                accessoryName = initial.accessoryName,
                wifi = wifi,
                hosts = info.hosts,
                port = info.port,
                publicKey = info.publicKey
            )
        }
    }

    /**
     * Keeps the Bluetooth iAP2 link serviced during Wi-Fi handoff and the session, capturing any
     * `0x4301` (`CarPlayStartSession`) into [startSession]. Never returns; throws when closed.
     */
    suspend fun keepAlive(): Nothing = coroutineScope {
        if (takesSongs) launch { songs.run(link::send) }
        link.serve { message ->
            log.rx("IAP2", "Message 0x%04X".format(message.messageId))
            songs.onMessage(message)
            if (message.messageId == Iap2Constants.MSG_CARPLAY_START_SESSION) onStartSession(message)
        }
    }

    private fun onStartSession(message: Iap2ControlMessage): CarPlayStartInfo {
        val info = parseStartSession(message)
        log.info(
            "IAP2",
            "StartSession: hosts=${info.hosts.ifEmpty { listOf("(none)") }} port=${info.port} " +
                "hasWifi=${!info.ssidOverride.isNullOrEmpty()} hasKey=${info.publicKey != null}"
        )
        _startSession.value = info
        return info
    }

    private fun parseStartSession(start: Iap2ControlMessage): CarPlayStartInfo {
        val group = start.param(1)?.asGroup().orEmpty()
        fun text(id: Int) = group.firstOrNull { it.id == id }?.asUtf8String()?.takeIf { it.isNotEmpty() }
        return CarPlayStartInfo(
            ssidOverride = text(0),
            passphraseOverride = text(1),
            hosts = group.filter { it.id == 3 }.map { it.asUtf8String() }.filter { it.isNotEmpty() },
            port = start.param(2)?.asUnsigned()?.takeIf { it in 1..65535 }?.toInt() ?: DEFAULT_AIRPLAY_PORT,
            publicKey = start.param(4)?.asUtf8String()?.takeIf { it.matches(KEY_HEX) }
                ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray(),
            channel = group.firstOrNull { it.id == 2 }?.takeIf { it.data.size in setOf(1, 2, 4) }?.asUnsigned()?.toInt()?.takeIf { it > 0 }
        )
    }

    private fun wifiConfig(message: Iap2ControlMessage) = WifiCredentials(
        ssid = message.param(Iap2Constants.WIFI_CONFIG_PARAM_SSID)?.asUtf8String().orEmpty(),
        passphrase = message.param(Iap2Constants.WIFI_CONFIG_PARAM_PASSPHRASE)?.asUtf8String().orEmpty(),
        channel = message.param(Iap2Constants.WIFI_CONFIG_PARAM_CHANNEL)?.asUnsigned()?.toInt()?.takeIf { it > 0 },
        bssid = message.param(Iap2Constants.WIFI_CONFIG_PARAM_BSSID)?.data?.takeIf { it.size == 6 }
            ?.joinToString(":") { "%02X".format(it) }
    )

    /** Version 2 coprocessors (RSA) sign a 20-byte digest, version 3 ones (ECDSA) a 32-byte one. */
    private fun challengeSize(certificate: ByteArray): Int {
        val algorithm = runCatching {
            CertificateFactory.getInstance("X.509").generateCertificates(certificate.inputStream()).first().publicKey.algorithm
        }.getOrNull()
        return if (algorithm == "RSA") 20 else 32
    }

    private suspend fun send(id: Int, vararg params: Iap2Param) {
        log.tx("IAP2", "Message 0x%04X".format(id))
        link.send(Iap2ControlMessage(id, params.toList()))
    }

    /** Waits for one of [ids], skipping subscriptions and other messages this sender does not serve. */
    private suspend fun await(vararg ids: Int): Iap2ControlMessage {
        while (true) {
            val message = link.receive()
            log.rx("IAP2", "Message 0x%04X".format(message.messageId))
            if (message.messageId in ids) return message
            songs.onMessage(message) // cars subscribe early
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
        const val START_SESSION_TIMEOUT_MS = 3_000L
        const val WIFI_REQUEST_REPEAT_MS = 4_000L
        const val DEFAULT_AIRPLAY_PORT = 7000
        val KEY_HEX = Regex("[0-9a-fA-F]{64}")
    }
}
