package dev.carplaysender.protocol.iap2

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
    private val logTag: String = "IAP2-WIFI"
) {
    private val link = Iap2DeviceLink(transport, log, logTag)

    /** Runs the tunnel until the head unit closes it or the coroutine is cancelled. */
    suspend fun run() {
        link.open()
        log.info(logTag, "Link established")

        send(Iap2Constants.MSG_START_IDENTIFICATION)
        val ident = await(Iap2Constants.MSG_IDENTIFICATION_INFO)
        val name = ident.param(0)?.asUtf8String() ?: "CarPlay accessory"
        fun formatMsgIds(paramId: Int): String {
            val d = ident.param(paramId)?.data ?: return "none"
            val ids = buildList {
                for (i in 0 until d.size - 1 step 2) {
                    add(((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF))
                }
            }
            return if (ids.isEmpty()) "none" else ids.joinToString(",") { "0x%04X".format(it) }
        }
        send(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        log.info(logTag, "Identified $name [sentByAcc=${formatMsgIds(6)} | rxFromDev=${formatMsgIds(7)}]")

        send(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        val certificate = await(Iap2Constants.MSG_AUTH_CERT).param(0)?.data ?: ByteArray(0)
        val challenge = ByteArray(challengeSize(certificate)).also(SecureRandom()::nextBytes)
        send(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE, Iap2Param(0, challenge))
        await(Iap2Constants.MSG_AUTH_RESPONSE)
        send(Iap2Constants.MSG_AUTH_SUCCEEDED)
        log.info(logTag, "Authenticated $name")

        while (true) {
            val msg = link.receive()
            log.rx(logTag, "Message 0x%04X (${msg.params.size} params)".format(msg.messageId))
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
        }
    }
}
