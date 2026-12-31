package dev.carplaysender.protocol.rtsp

import dev.carplaysender.protocol.bplist.BplistDecoder
import dev.carplaysender.protocol.bplist.BplistEncoder
import dev.carplaysender.protocol.bplist.PlistValue
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

data class RtspRequest(
    val method: String,
    val uri: String,
    val cSeq: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray = ByteArray(0)
) {
    fun encode(): ByteArray {
        val sb = StringBuilder()
        sb.append("$method $uri RTSP/1.0\r\n")
        sb.append("CSeq: $cSeq\r\n")
        for ((k, v) in headers) {
            if (!k.equals("CSeq", ignoreCase = true) && !k.equals("Content-Length", ignoreCase = true)) {
                sb.append("$k: $v\r\n")
            }
        }
        if (body.isNotEmpty()) {
            sb.append("Content-Length: ${body.size}\r\n")
        }
        sb.append("\r\n")
        val headerBytes = sb.toString().toByteArray(StandardCharsets.US_ASCII)
        val out = ByteArrayOutputStream(headerBytes.size + body.size)
        out.write(headerBytes)
        out.write(body)
        return out.toByteArray()
    }

    companion object {
        fun withBplist(
            method: String,
            uri: String,
            cSeq: Int,
            plist: PlistValue,
            extraHeaders: Map<String, String> = emptyMap()
        ): RtspRequest {
            val encoded = BplistEncoder.encode(plist)
            val hdrs = LinkedHashMap<String, String>(extraHeaders)
            hdrs["Content-Type"] = "application/x-apple-binary-plist"
            return RtspRequest(method, uri, cSeq, hdrs, encoded)
        }
    }
}

data class RtspResponse(
    val statusCode: Int,
    val reasonPhrase: String,
    val headers: Map<String, String>,
    val body: ByteArray
) {
    val cSeq: Int? get() = header("CSeq")?.toIntOrNull()

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    fun bodyAsPlist(): PlistValue? {
        if (body.isEmpty()) return null
        return BplistDecoder.decode(body)
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is RtspResponse &&
            statusCode == other.statusCode &&
            reasonPhrase == other.reasonPhrase &&
            headers == other.headers &&
            body.contentEquals(other.body))

    override fun hashCode(): Int {
        var r = statusCode
        r = 31 * r + reasonPhrase.hashCode()
        r = 31 * r + headers.hashCode()
        r = 31 * r + body.contentHashCode()
        return r
    }
}

object RtspParser {
    private val HEADER_END = "\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
    const val MAX_HEADER_BYTES = 64 * 1024
    const val MAX_BODY_BYTES = 8 * 1024 * 1024

    /**
     * Parses a complete request (the head unit sends these on the event channel).
     * Same contract as [parseResponse].
     */
    fun parseRequest(buffer: ByteArray, length: Int = buffer.size): Pair<RtspRequest, Int>? {
        val message = parseMessage(buffer, length) ?: return null
        val parts = message.startLine.split(" ")
        require(parts.size == 3 && parts[2].startsWith("RTSP/")) { "Malformed RTSP request line: ${message.startLine}" }
        val cSeq = message.headers.entries.firstOrNull { it.key.equals("CSeq", ignoreCase = true) }
            ?.value?.toIntOrNull() ?: 0
        return RtspRequest(parts[0], parts[1], cSeq, message.headers, message.body) to message.size
    }

    /**
     * Parses a complete RTSP/1.0 response from a byte buffer.
     * Returns null if more bytes are needed; otherwise returns Pair(response, bytesConsumed).
     * Throws IllegalArgumentException on malformed input or when a size limit is exceeded.
     */
    fun parseResponse(buffer: ByteArray, length: Int = buffer.size): Pair<RtspResponse, Int>? {
        val message = parseMessage(buffer, length) ?: return null
        val statusParts = message.startLine.split(" ", limit = 3)
        require(statusParts.size >= 2 && statusParts[0].startsWith("RTSP/")) {
            "Malformed RTSP status line: ${message.startLine}"
        }
        val reason = if (statusParts.size == 3) statusParts[2] else ""
        return RtspResponse(statusParts[1].toInt(), reason, message.headers, message.body) to message.size
    }

    private class RawMessage(val startLine: String, val headers: Map<String, String>, val body: ByteArray, val size: Int)

    private fun parseMessage(buffer: ByteArray, length: Int): RawMessage? {
        val headerEndIdx = indexOfSubArray(buffer, minOf(length, MAX_HEADER_BYTES), HEADER_END)
        if (headerEndIdx < 0) {
            require(length < MAX_HEADER_BYTES) { "RTSP header exceeds $MAX_HEADER_BYTES bytes" }
            return null
        }

        val headerStr = String(buffer, 0, headerEndIdx, StandardCharsets.US_ASCII)
        val lines = headerStr.split("\r\n")
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim()] = line.substring(colon + 1).trim()
            }
        }

        val contentLength = headers.entries
            .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
            ?.value?.let { raw ->
                val n = raw.toLongOrNull()
                require(n != null && n in 0..MAX_BODY_BYTES) { "Invalid RTSP Content-Length: $raw" }
                n.toInt()
            } ?: 0

        val bodyStart = headerEndIdx + 4
        val totalSize = bodyStart + contentLength
        if (length < totalSize) return null

        val body = if (contentLength > 0) {
            buffer.copyOfRange(bodyStart, totalSize)
        } else {
            ByteArray(0)
        }
        return RawMessage(lines[0], headers, body, totalSize)
    }

    private fun indexOfSubArray(haystack: ByteArray, limit: Int, needle: ByteArray): Int {
        outer@ for (i in 0..limit - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
