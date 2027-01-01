package dev.carplaysender.protocol.iap2

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.session.ProtocolLog
import java.security.SecureRandom
import java.security.cert.CertificateFactory

/**
 * Runs the iAP2 link and control session over either an AirPlay Wi-Fi DataStream tunnel
 * (stream type 130) or legacy RTSP `iAPSendMessage` commands (used by BMW/Mini EntryEVO).
 *
 * Head units such as BMW/Mini NBT Evo / EntryEVO require this secondary control link after Wi-Fi
 * handoff; without it they can show no picture or drop the CarPlay session after ~10 seconds.
 */
class Iap2Tunnel(
    transport: ByteStreamTransport,
    private val log: ProtocolLog,
    private val logTag: String = "IAP2-WIFI",
    private val deviceUuid: String? = null,
    private val deviceName: String? = null,
    nowPlaying: StateFlow<TrackInfo?> = MutableStateFlow(null)
) {
    private val link = Iap2DeviceLink(transport, log, logTag)
    private val songs = NowPlayingUpdates(nowPlaying, log, logTag)

    /** Runs the tunnel until the head unit closes it or the coroutine is cancelled. */
    suspend fun run() {
        link.open()
        log.info(logTag, "Link established")

        send(Iap2Constants.MSG_START_IDENTIFICATION)
        val ident = await(Iap2Constants.MSG_IDENTIFICATION_INFO)
        val name = ident.param(0)?.asUtf8String() ?: "CarPlay accessory"
        fun parseMsgIds(paramId: Int): Set<Int> {
            val d = ident.param(paramId)?.data ?: return emptySet()
            return buildSet {
                for (i in 0 until d.size - 1 step 2) {
                    add(((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF))
                }
            }
        }
        fun formatMsgIds(ids: Set<Int>): String =
            if (ids.isEmpty()) "none" else ids.joinToString(",") { "0x%04X".format(it) }
        val sentByAcc = parseMsgIds(6)
        val rxFromDev = parseMsgIds(7)
        send(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        log.info(logTag, "Identified $name [sentByAcc=${formatMsgIds(sentByAcc)} | rxFromDev=${formatMsgIds(rxFromDev)}]")

        send(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        val certificate = await(Iap2Constants.MSG_AUTH_CERT).param(0)?.data ?: ByteArray(0)
        val challenge = ByteArray(challengeSize(certificate)).also(SecureRandom()::nextBytes)
        send(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE, Iap2Param(0, challenge))
        await(Iap2Constants.MSG_AUTH_RESPONSE)
        send(Iap2Constants.MSG_AUTH_SUCCEEDED)
        log.info(logTag, "Authenticated $name")

        // Report device identity updates explicitly requested in rxFromDev so head units
        // (such as BMW/Mini EntryEVO) can correlate the Wi-Fi CarPlay session with Bluetooth.
        if (Iap2Constants.MSG_DEVICE_UUID_UPDATE in rxFromDev && !deviceUuid.isNullOrEmpty()) {
            send(Iap2Constants.MSG_DEVICE_UUID_UPDATE, Iap2Param(0, deviceUuid.toByteArray(Charsets.UTF_8) + 0))
        }
        if (Iap2Constants.MSG_DEVICE_INFO_UPDATE in rxFromDev && !deviceName.isNullOrEmpty()) {
            send(Iap2Constants.MSG_DEVICE_INFO_UPDATE, Iap2Param(0, deviceName.toByteArray(Charsets.UTF_8) + 0))
        }
        if (Iap2Constants.MSG_DEVICE_LANGUAGE_UPDATE in rxFromDev) {
            send(Iap2Constants.MSG_DEVICE_LANGUAGE_UPDATE, Iap2Param(0, "en".toByteArray(Charsets.UTF_8) + 0))
        }

        coroutineScope {
            if (rxFromDev.isEmpty() || Iap2Constants.MSG_NOW_PLAYING_UPDATE in rxFromDev) launch { songs.run(link::send) }
            link.serve { msg ->
                log.rx(logTag, "Message 0x%04X (${msg.params.size} params)".format(msg.messageId))
                songs.onMessage(msg)
            }
        }
    }

    private fun challengeSize(certificate: ByteArray): Int {
        val algorithm = runCatching {
            CertificateFactory.getInstance("X.509").generateCertificates(certificate.inputStream()).first().publicKey.algorithm
        }.getOrNull()
        return if (algorithm == "RSA") 20 else 32
    }

    private suspend fun send(id: Int, vararg params: Iap2Param) {
        log.tx(logTag, "Message 0x%04X".format(id))
        link.send(Iap2ControlMessage(id, params.toList()))
    }

    private suspend fun await(id: Int): Iap2ControlMessage {
        while (true) {
            val message = link.receive()
            log.rx(logTag, "Message 0x%04X".format(message.messageId))
            if (message.messageId == id) return message
            songs.onMessage(message)
        }
    }
}
