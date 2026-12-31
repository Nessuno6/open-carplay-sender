package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ByteStreamTransport
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.crypto.HapEncryptedStream
import dev.carplaysender.protocol.rtsp.RtspParser
import dev.carplaysender.protocol.rtsp.RtspRequest
import dev.carplaysender.protocol.rtsp.RtspResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Accumulates stream bytes, decrypting them once a cipher is set. */
internal class MessageReader(private val transport: ByteStreamTransport) {
    var cipher: HapEncryptedStream? = null
    private var plain = ByteArray(0)
    private val chunk = ByteArray(16 * 1024)

    /** Returns the next message [parse] recognises, or null at a clean end of stream. */
    suspend fun <T> next(parse: (ByteArray) -> Pair<T, Int>?): T? {
        while (true) {
            parse(plain)?.let { (message, consumed) ->
                plain = plain.copyOfRange(consumed, plain.size)
                return message
            }
            val count = transport.read(chunk)
            if (count < 0) {
                if (plain.isNotEmpty()) throw IOException("Connection closed inside a message")
                return null
            }
            val bytes = chunk.copyOf(count)
            plain += cipher?.feed(bytes) ?: bytes
        }
    }

    /** True if bytes are buffered; switching to encryption then would lose the boundary. */
    val hasBufferedData: Boolean get() = plain.isNotEmpty()
}

class RtspStatusException(val status: Int, request: String) : IOException("Head unit answered $status to $request")

/** One-request-at-a-time RTSP client for the control connection. */
class RtspClient(
    private val transport: ByteStreamTransport,
    private val host: String,
    private val log: ProtocolLog,
    private val timeoutMs: Long = 10_000L
) {
    private val mutex = Mutex()
    private val reader = MessageReader(transport)
    private var cipher: HapEncryptedStream? = null
    private var cSeq = 0

    fun enableEncryption(stream: HapEncryptedStream) {
        check(!reader.hasBufferedData) { "Unexpected data before encryption was enabled" }
        cipher = stream
        reader.cipher = stream
    }

    suspend fun request(
        method: String,
        path: String,
        plist: PlistValue? = null,
        body: ByteArray = plist?.let(BplistEncoder::encode) ?: ByteArray(0),
        contentType: String? = if (plist != null) PLIST else null,
        extraHeaders: Map<String, String> = emptyMap(),
        quiet: Boolean = false,
        timeoutMs: Long = this.timeoutMs
    ): RtspResponse = mutex.withLock {
        val seq = ++cSeq
        val headers = buildMap {
            put("User-Agent", USER_AGENT)
            if (contentType != null) put("Content-Type", contentType)
            putAll(extraHeaders)
        }
        val uri = if (path == "*") path else "rtsp://$host$path"
        val wire = RtspRequest(method, uri, seq, headers, body).encode()
        if (!quiet) log.tx("RTSP", "$method $path #$seq (${body.size} B)")
        // Not withTimeout: its exception would end a child coroutine silently instead of failing the session.
        withTimeoutOrNull(timeoutMs) {
            transport.write(cipher?.encrypt(wire) ?: wire)
            transport.flush()
            val response = reader.next(RtspParser::parseResponse)
                ?: throw IOException("Head unit closed the control connection during $method $path")
            if (response.cSeq != null && response.cSeq != seq) {
                throw IOException("Response out of order: CSeq ${response.cSeq}, expected $seq")
            }
            if (!quiet) log.rx("RTSP", "${response.statusCode} ${response.reasonPhrase} #$seq (${response.body.size} B)")
            if (response.statusCode !in 200..299) {
                if (!quiet) {
                    val ct = response.header("Content-Type")?.let { " ct=$it" }.orEmpty()
                    val preview = if (response.body.isNotEmpty()) {
                        val slice = response.body.copyOf(minOf(response.body.size, 64))
                        " body=${slice.joinToString(" ") { "%02X".format(it) }}"
                    } else ""
                    log.info("RTSP", "Error ${response.statusCode} on $method $path$ct$preview")
                }
                throw RtspStatusException(response.statusCode, "$method $path")
            }
            response
        } ?: throw IOException("Head unit did not answer $method $path in time")
    }

    companion object {
        const val PLIST = "application/x-apple-binary-plist"
        const val PAIRING = "application/pairing+tlv8"
        private const val USER_AGENT = "OpenCarPlaySender/0.2"
    }
}
