package dev.carplaysender.protocol.iap2

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.session.ProtocolLog
import java.security.SecureRandom
import java.security.cert.CertificateFactory

/**
 * Runs the iAP2 link and control session over an AirPlay Wi-Fi DataStream tunnel (stream type 130).
 *
 * Head units such as BMW/Mini NBT Evo require this secondary control link after Wi-Fi handoff;
 * without it they can show no picture or drop the CarPlay session after ~10 seconds.
 */
class Iap2Tunnel(transport: ByteStreamTransport, private val log: ProtocolLog) {
    private val link = Iap2DeviceLink(transport)

    /** Runs the tunnel until the head unit closes it or the coroutine is cancelled. */
    suspend fun run() {
        link.open()
        log.info("IAP2-WIFI", "Link established")

        send(Iap2Constants.MSG_START_IDENTIFICATION)
        val name = await(Iap2Constants.MSG_IDENTIFICATION_INFO).param(0)?.asUtf8String() ?: "CarPlay accessory"
        send(Iap2Constants.MSG_IDENTIFICATION_ACCEPTED)
        log.info("IAP2-WIFI", "Identified $name")

        send(Iap2Constants.MSG_REQUEST_AUTH_CERT)
        val certificate = await(Iap2Constants.MSG_AUTH_CERT).param(0)?.data ?: ByteArray(0)
        val challenge = ByteArray(challengeSize(certificate)).also(SecureRandom()::nextBytes)
        send(Iap2Constants.MSG_REQUEST_AUTH_CHALLENGE, Iap2Param(0, challenge))
        await(Iap2Constants.MSG_AUTH_RESPONSE)
        send(Iap2Constants.MSG_AUTH_SUCCEEDED)
        log.info("IAP2-WIFI", "Authenticated $name")

        while (true) {
            val msg = link.receive()
            log.rx("IAP2-WIFI", "Message 0x%04X".format(msg.messageId))
        }
    }

    private fun challengeSize(certificate: ByteArray): Int {
        val algorithm = runCatching {
            CertificateFactory.getInstance("X.509").generateCertificates(certificate.inputStream()).first().publicKey.algorithm
        }.getOrNull()
        return if (algorithm == "RSA") 20 else 32
    }

    private suspend fun send(id: Int, vararg params: Iap2Param) {
        log.tx("IAP2-WIFI", "Message 0x%04X".format(id))
        link.send(Iap2ControlMessage(id, params.toList()))
    }

    private suspend fun await(id: Int): Iap2ControlMessage {
        while (true) {
            val message = link.receive()
            log.rx("IAP2-WIFI", "Message 0x%04X".format(message.messageId))
            if (message.messageId == id) return message
        }
    }
}
