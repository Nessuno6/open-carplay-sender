package dev.carplaysender.protocol.iap2

/**
 * iAP2 Link Layer packet:
 * [0xFF][0x5A][Length:u16BE][Control:u8][Seq:u8][Ack:u8][SessionId:u8][HdrChecksum:u8]
 * Optional: [Payload...][PayloadChecksum:u8]
 *
 * Checksum invariant: (sum(bytes) + checksum) mod 256 == 0.
 */
data class Iap2LinkPacket(
    val controlFlags: Int,
    val seqNum: Int,
    val ackNum: Int,
    val sessionId: Int,
    val payload: ByteArray = ByteArray(0)
) {
    val isSyn: Boolean get() = (controlFlags and Iap2Constants.CTRL_SYN) != 0
    val isAck: Boolean get() = (controlFlags and Iap2Constants.CTRL_ACK) != 0
    val isEak: Boolean get() = (controlFlags and Iap2Constants.CTRL_EAK) != 0
    val isRst: Boolean get() = (controlFlags and Iap2Constants.CTRL_RST) != 0
    val isSlp: Boolean get() = (controlFlags and Iap2Constants.CTRL_SLP) != 0

    fun encode(): ByteArray {
        val totalLen = if (payload.isEmpty()) {
            Iap2Constants.HEADER_SIZE
        } else {
            Iap2Constants.HEADER_SIZE + payload.size + 1
        }
        require(totalLen <= 0xFFFF) { "iAP2 link packet too long for its u16 length: $totalLen" }
        val out = ByteArray(totalLen)
        out[0] = Iap2Constants.SOP_MSB
        out[1] = Iap2Constants.SOP_LSB
        out[2] = ((totalLen ushr 8) and 0xFF).toByte()
        out[3] = (totalLen and 0xFF).toByte()
        out[4] = (controlFlags and 0xFF).toByte()
        out[5] = (seqNum and 0xFF).toByte()
        out[6] = (ackNum and 0xFF).toByte()
        out[7] = (sessionId and 0xFF).toByte()
        out[8] = calcChecksum(out, 0, 8)

        if (payload.isNotEmpty()) {
            payload.copyInto(out, destinationOffset = 9)
            out[totalLen - 1] = calcChecksum(payload, 0, payload.size)
        }
        return out
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is Iap2LinkPacket &&
            controlFlags == other.controlFlags &&
            seqNum == other.seqNum &&
            ackNum == other.ackNum &&
            sessionId == other.sessionId &&
            payload.contentEquals(other.payload))

    override fun hashCode(): Int {
        var r = controlFlags
        r = 31 * r + seqNum
        r = 31 * r + ackNum
        r = 31 * r + sessionId
        r = 31 * r + payload.contentHashCode()
        return r
    }

    companion object {
        fun calcChecksum(data: ByteArray, offset: Int, length: Int): Byte {
            var sum = 0
            for (i in offset until offset + length) {
                sum += data[i].toInt() and 0xFF
            }
            return ((0x100 - (sum and 0xFF)) and 0xFF).toByte()
        }

        fun verifyChecksum(data: ByteArray, offset: Int, lengthIncludingChecksum: Int): Boolean {
            var sum = 0
            for (i in offset until offset + lengthIncludingChecksum) {
                sum += data[i].toInt() and 0xFF
            }
            return (sum and 0xFF) == 0
        }

        fun decode(bytes: ByteArray): Iap2LinkPacket {
            require(bytes.size >= Iap2Constants.HEADER_SIZE) { "iAP2 packet too short: ${bytes.size}" }
            require(bytes[0] == Iap2Constants.SOP_MSB && bytes[1] == Iap2Constants.SOP_LSB) {
                "Invalid iAP2 SOP bytes"
            }
            val length = ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            require(length == bytes.size) { "Length field ($length) != actual size (${bytes.size})" }
            require(verifyChecksum(bytes, 0, 9)) { "iAP2 header checksum mismatch" }

            val control = bytes[4].toInt() and 0xFF
            val seq = bytes[5].toInt() and 0xFF
            val ack = bytes[6].toInt() and 0xFF
            val session = bytes[7].toInt() and 0xFF

            val payload = if (length > Iap2Constants.HEADER_SIZE) {
                require(length >= Iap2Constants.HEADER_SIZE + 2) { "Truncated payload/checksum" }
                val payloadLen = length - Iap2Constants.HEADER_SIZE - 1
                require(verifyChecksum(bytes, 9, payloadLen + 1)) { "iAP2 payload checksum mismatch" }
                bytes.copyOfRange(9, 9 + payloadLen)
            } else {
                ByteArray(0)
            }

            return Iap2LinkPacket(control, seq, ack, session, payload)
        }

        /** Standard SYN payload proposing a single Control Session (id=1, type=0, ver=1). */
        fun buildSyn(
            seqNum: Int = 99,
            maxOutstanding: Int = 5,
            maxPacketSize: Int = 2048,
            retransmitTimeoutMs: Int = 4000,
            cumulativeAckTimeoutMs: Int = 1000,
            maxRetransmissions: Int = 4,
            maxCumulativeAcks: Int = 3,
            controlSessionId: Int = 1
        ): Iap2LinkPacket {
            val payload = byteArrayOf(
                0x01, // link version
                maxOutstanding.toByte(),
                ((maxPacketSize ushr 8) and 0xFF).toByte(), (maxPacketSize and 0xFF).toByte(),
                ((retransmitTimeoutMs ushr 8) and 0xFF).toByte(), (retransmitTimeoutMs and 0xFF).toByte(),
                ((cumulativeAckTimeoutMs ushr 8) and 0xFF).toByte(), (cumulativeAckTimeoutMs and 0xFF).toByte(),
                maxRetransmissions.toByte(),
                maxCumulativeAcks.toByte(),
                // Session descriptor: Control Session
                controlSessionId.toByte(), 0x00, 0x01
            )
            return Iap2LinkPacket(
                controlFlags = Iap2Constants.CTRL_SYN,
                seqNum = seqNum,
                ackNum = 0,
                sessionId = 0,
                payload = payload
            )
        }
    }
}
