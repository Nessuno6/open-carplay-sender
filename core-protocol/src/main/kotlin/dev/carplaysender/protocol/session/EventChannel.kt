package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.crypto.HapEncryptedStream
import dev.carplaysender.protocol.rtsp.RtspParser

/**
 * The encrypted connection on which the head unit sends commands: input reports, keyframe
 * requests, night mode and so on. Every request is acknowledged before it is handled, except
 * `changeModes`, whose answer says what came of it.
 */
class EventChannel(
    private val transport: ByteStreamTransport,
    private val cipher: HapEncryptedStream,
    /** What it returns is the body of the answer, for `changeModes` only. */
    private val onCommand: (type: String, body: PlistValue.PDict) -> PlistValue.PDict?,
    private val log: ProtocolLog
) {
    /** Returns when the head unit closes the channel. */
    suspend fun run() = transport.use { serve() }

    private suspend fun serve() {
        val reader = MessageReader(transport).also { it.cipher = cipher }
        while (true) {
            val request = reader.next(RtspParser::parseRequest) ?: return
            val body = try {
                BplistDecoder.decode(request.body) as? PlistValue.PDict
            } catch (e: IllegalArgumentException) {
                log.info("EVENT", "Ignored malformed ${request.method} ${request.uri}: ${e.message}")
                null
            }
            val type = body?.string("type").orEmpty()
            if (body != null && type == "changeModes") {
                answer(request.cSeq, handle(type, body))
            } else {
                answer(request.cSeq, null)
                if (body != null) handle(type, body)
            }
        }
    }

    private fun handle(type: String, body: PlistValue.PDict): PlistValue.PDict? = try {
        onCommand(type, body)
    } catch (e: IllegalArgumentException) {
        log.info("EVENT", "Ignored malformed $type: ${e.message}")
        null
    }

    private suspend fun answer(cSeq: Int?, plist: PlistValue.PDict?) {
        val body = plist?.let(BplistEncoder::encode) ?: ByteArray(0)
        val type = if (plist != null) "Content-Type: ${RtspClient.PLIST}\r\n" else ""
        transport.write(cipher.encrypt("RTSP/1.0 200 OK\r\nCSeq: $cSeq\r\n${type}Content-Length: ${body.size}\r\n\r\n".toByteArray() + body))
        transport.flush()
    }
}
