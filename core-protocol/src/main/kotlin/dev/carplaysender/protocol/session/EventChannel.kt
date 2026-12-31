package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.crypto.HapEncryptedStream
import dev.carplaysender.protocol.rtsp.RtspParser

/**
 * The encrypted connection on which the head unit sends commands: input reports, keyframe
 * requests, night mode and so on. Every request is acknowledged before it is handled.
 */
class EventChannel(
    private val transport: ByteStreamTransport,
    private val cipher: HapEncryptedStream,
    private val onCommand: (type: String, body: PlistValue.PDict) -> Unit,
    private val log: ProtocolLog
) {
    /** Returns when the head unit closes the channel. */
    suspend fun run() = transport.use { serve() }

    private suspend fun serve() {
        val reader = MessageReader(transport).also { it.cipher = cipher }
        while (true) {
            val request = reader.next(RtspParser::parseRequest) ?: return
            val ack = "RTSP/1.0 200 OK\r\nCSeq: ${request.cSeq}\r\nContent-Length: 0\r\n\r\n"
            transport.write(cipher.encrypt(ack.toByteArray()))
            transport.flush()
            try {
                val body = BplistDecoder.decode(request.body) as? PlistValue.PDict ?: continue
                onCommand(body.string("type").orEmpty(), body)
            } catch (e: IllegalArgumentException) {
                log.info("EVENT", "Ignored malformed ${request.method} ${request.uri}: ${e.message}")
            }
        }
    }
}
