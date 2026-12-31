package dev.carplaysender.protocol.iap2

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.api.WifiCredentials
import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.CertificateFactory

/** Where the head unit wants the AirPlay session opened. */
class CarPlayEndpoint(
    val accessoryName: String,
    val wifi: WifiCredentials,
    val hosts: List<String>,
    val port: Int,
    /** Long-term Ed25519 key the AirPlay side must prove, or null if the head unit sent none. */
    val publicKey: ByteArray? = null
)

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
    private val log: ProtocolLog
) {
    constructor(transport: ByteStreamTransport, log: ProtocolLog) : this(transport, START_SESSION_TIMEOUT_MS, log)
    private val link = Iap2DeviceLink(transport, log)

    suspend fun negotiate(): CarPlayEndpoint = withTimeoutOrNull(TIMEOUT_MS) {
        link.open()
        log.info("IAP2", "Link established")

        send(Iap2Constants.MSG_START_IDENTIFICATION)
        val name = await(Iap2Constants.MSG_IDENTIFICATION_INFO).param(0)?.asUtf8String() ?: "CarPlay accessory"
        send(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        log.info("IAP2", "Identified $name")

        send(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        val certificate = await(Iap2Constants.MSG_AUTH_CERT).param(0)?.data ?: ByteArray(0)
        val challenge = ByteArray(challengeSize(certificate)).also(SecureRandom()::nextBytes)
        send(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE, Iap2Param(0, challenge))
        await(Iap2Constants.MSG_AUTH_RESPONSE)
        send(Iap2Constants.MSG_AUTH_SUCCEEDED)

        send(Iap2Constants.MSG_REQUEST_ACCESSORY_WIFI_CONFIG)
        send(Iap2Constants.MSG_WIRELESS_CARPLAY_UPDATE, Iap2Param(0, byteArrayOf(1)))
        var wifi = wifiConfig(await(Iap2Constants.MSG_ACCESSORY_WIFI_CONFIG))

        val wireless = Iap2ControlMessage.encodeParams(listOf(Iap2Param(0, byteArrayOf(1))))
        send(Iap2Constants.MSG_CARPLAY_AVAILABILITY, Iap2Param(1, wireless))
        // BMW/Mini NBT Evo units send 0x5703 with Wi-Fi AP credentials and never send 0x4301;
        // after a brief grace period, proceed using the gateway host on port 7000.
        val start = withTimeoutOrNull(startSessionTimeoutMs) { await(Iap2Constants.MSG_CARPLAY_START_SESSION) }

        if (start == null) {
            if (wifi.ssid.isEmpty()) throw IOException("Head unit sent no Wi-Fi network name")
            log.info("IAP2", "No 0x4301 received; continuing with Wi-Fi '${wifi.ssid}' on port $DEFAULT_AIRPLAY_PORT")
            CarPlayEndpoint(
                accessoryName = name,
                wifi = wifi,
                hosts = emptyList(),
                port = DEFAULT_AIRPLAY_PORT,
                publicKey = null
            )
        } else {
            val group = start.param(1)?.asGroup().orEmpty()
            fun text(id: Int) = group.firstOrNull { it.id == id }?.asUtf8String()?.takeIf { it.isNotEmpty() }
            wifi = wifi.copy(ssid = text(0) ?: wifi.ssid, passphrase = text(1) ?: wifi.passphrase)
            if (wifi.ssid.isEmpty()) throw IOException("Head unit sent no Wi-Fi network name")
            CarPlayEndpoint(
                accessoryName = name,
                wifi = wifi,
                hosts = group.filter { it.id == 3 }.map { it.asUtf8String() }.filter { it.isNotEmpty() },
                port = start.param(2)?.asUnsigned()?.takeIf { it in 1..65535 }?.toInt() ?: DEFAULT_AIRPLAY_PORT,
                publicKey = start.param(4)?.asUtf8String()?.takeIf { it.matches(KEY_HEX) }
                    ?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
            )
        }
    } ?: throw IOException("Head unit did not complete the Bluetooth setup in time")

    /** Keeps the link serviced during the session. Never returns; throws when the head unit closes it. */
    suspend fun keepAlive(): Nothing {
        while (true) log.rx("IAP2", "Message 0x%04X".format(link.receive().messageId))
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

    /** Waits for [id], skipping subscriptions and other messages this sender does not serve. */
    private suspend fun await(id: Int): Iap2ControlMessage {
        while (true) {
            val message = link.receive()
            log.rx("IAP2", "Message 0x%04X".format(message.messageId))
            if (message.messageId == id) return message
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
        const val START_SESSION_TIMEOUT_MS = 3_000L
        const val DEFAULT_AIRPLAY_PORT = 7000
        val KEY_HEX = Regex("[0-9a-fA-F]{64}")
    }
}
