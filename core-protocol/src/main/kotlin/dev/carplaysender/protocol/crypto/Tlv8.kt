package dev.carplaysender.protocol.crypto

import java.io.ByteArrayOutputStream

/**
 * Apple HAP TLV8 encoder/decoder.
 * Automatically fragments values > 255 bytes into consecutive items with the same tag
 * and reassembles consecutive identical tags on decode per HAP-Specification-Non-Commercial.
 * Separate items that repeat a tag (list responses) do not fit a map and are rejected.
 */
object Tlv8 {
    const val TAG_METHOD = 0x00
    const val TAG_IDENTIFIER = 0x01
    const val TAG_SALT = 0x02
    const val TAG_PUBLIC_KEY = 0x03
    const val TAG_PROOF = 0x04
    const val TAG_ENCRYPTED_DATA = 0x05
    const val TAG_STATE = 0x06
    const val TAG_ERROR = 0x07
    const val TAG_SIGNATURE = 0x0A
    const val TAG_CERTIFICATE = 0x09
    const val TAG_FLAGS = 0x13

    fun encode(items: List<Pair<Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((tag, value) in items) {
            if (value.isEmpty()) {
                out.write(tag and 0xFF)
                out.write(0)
            } else {
                var offset = 0
                while (offset < value.size) {
                    val chunk = minOf(255, value.size - offset)
                    out.write(tag and 0xFF)
                    out.write(chunk)
                    out.write(value, offset, chunk)
                    offset += chunk
                }
            }
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArrayOutputStream>()
        var pos = 0
        var previousTag = -1
        while (pos < bytes.size) {
            require(pos + 2 <= bytes.size) { "Truncated TLV8 header at $pos" }
            val tag = bytes[pos].toInt() and 0xFF
            val len = bytes[pos + 1].toInt() and 0xFF
            pos += 2
            require(pos + len <= bytes.size) { "Truncated TLV8 value for tag $tag (need $len)" }
            require(tag == previousTag || tag !in result || len == 0) { "Repeated TLV8 tag $tag" }
            previousTag = tag
            val stream = result.getOrPut(tag) { ByteArrayOutputStream() }
            stream.write(bytes, pos, len)
            pos += len
        }
        return result.mapValues { it.value.toByteArray() }
    }
}
