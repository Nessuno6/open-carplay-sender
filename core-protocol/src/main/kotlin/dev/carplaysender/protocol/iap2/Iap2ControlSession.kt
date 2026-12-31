package dev.carplaysender.protocol.iap2

import java.io.ByteArrayOutputStream

data class Iap2Param(
    val id: Int,
    val data: ByteArray
) {
    fun asUtf8String(): String = data.toString(Charsets.UTF_8).trimEnd('\u0000')

    /** Big-endian unsigned integer of 1, 2 or 4 bytes. */
    fun asUnsigned(): Long {
        require(data.size == 1 || data.size == 2 || data.size == 4) { "iAP2 param $id is not an integer" }
        return data.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
    }

    /** The nested parameters of a group. */
    fun asGroup(): List<Iap2Param> = Iap2ControlMessage.decodeParams(data, 0, data.size)

    override fun equals(other: Any?): Boolean =
        this === other || (other is Iap2Param && id == other.id && data.contentEquals(other.data))

    override fun hashCode(): Int = 31 * id + data.contentHashCode()
}

/**
 * iAP2 Control Session Message (CSM):
 * [0x40 0x40][Length:u16BE][MessageId:u16BE][Param0][Param1]...
 * Each Param: [ParamLen:u16BE][ParamId:u16BE][ParamData...]
 */
data class Iap2ControlMessage(
    val messageId: Int,
    val params: List<Iap2Param> = emptyList()
) {
    fun param(id: Int): Iap2Param? = params.firstOrNull { it.id == id }
    fun params(id: Int): List<Iap2Param> = params.filter { it.id == id }

    fun encode(): ByteArray {
        val paramBytes = encodeParams(params)
        val totalLen = 6 + paramBytes.size
        require(totalLen <= 0xFFFF) { "CSM too long for its u16 length: $totalLen" }
        val out = ByteArray(totalLen)
        out[0] = 0x40
        out[1] = 0x40
        out[2] = ((totalLen ushr 8) and 0xFF).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[4] = ((messageId ushr 8) and 0xFF).toByte()
        out[5] = (messageId and 0xFF).toByte()
        paramBytes.copyInto(out, destinationOffset = 6)
        return out
    }

    companion object {
        fun encodeParams(params: List<Iap2Param>): ByteArray {
            val body = ByteArrayOutputStream()
            for (p in params) {
                val pLen = 4 + p.data.size
                require(pLen <= 0xFFFF) { "CSM param ${p.id} too long for its u16 length: $pLen" }
                body.write((pLen ushr 8) and 0xFF)
                body.write(pLen and 0xFF)
                body.write((p.id ushr 8) and 0xFF)
                body.write(p.id and 0xFF)
                body.write(p.data)
            }
            return body.toByteArray()
        }

        /** Decodes every message in a link payload; the control session is a byte stream. */
        fun decodeAll(bytes: ByteArray): List<Iap2ControlMessage> {
            val messages = mutableListOf<Iap2ControlMessage>()
            var pos = 0
            while (pos < bytes.size) {
                require(bytes.size - pos >= 6) { "Truncated CSM header at $pos" }
                val len = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
                require(len in 6..bytes.size - pos) { "Invalid CSM length $len at $pos" }
                messages.add(decode(bytes.copyOfRange(pos, pos + len)))
                pos += len
            }
            return messages
        }

        /** Decodes exactly one message; use [decodeAll] when several may be concatenated. */
        fun decode(bytes: ByteArray): Iap2ControlMessage {
            require(bytes.size >= 6) { "CSM too short: ${bytes.size}" }
            require(bytes[0] == 0x40.toByte() && bytes[1] == 0x40.toByte()) {
                "Invalid CSM start marker"
            }
            val totalLen = ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            require(totalLen == bytes.size) { "Invalid CSM length: $totalLen" }
            val msgId = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[5].toInt() and 0xFF)

            return Iap2ControlMessage(msgId, decodeParams(bytes, 6, totalLen))
        }

        internal fun decodeParams(bytes: ByteArray, start: Int, end: Int): List<Iap2Param> {
            val params = mutableListOf<Iap2Param>()
            var pos = start
            while (pos < end) {
                require(pos + 4 <= end) { "Truncated CSM param header at $pos" }
                val pLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
                val pId = ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
                require(pLen >= 4 && pos + pLen <= end) { "Invalid CSM param length $pLen at $pos" }
                params.add(Iap2Param(pId, bytes.copyOfRange(pos + 4, pos + pLen)))
                pos += pLen
            }
            return params
        }
    }
}
