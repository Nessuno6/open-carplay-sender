package dev.carplaysender.protocol.rtsp

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 128-byte little-endian header prepended to every CarPlay TCP video packet.
 * Opcode 0 = video bitstream (AVCC 4-byte length-prefixed NALUs, encrypted when crypto enabled).
 * Opcode 1 = plaintext H.264 avcC (ISO/IEC 14496-15) codec configuration record.
 */
data class CarPlayVideoHeader(
    val payloadSize: Int,
    val opcode: Int,
    val flags: Int = 0,
    val timestamp: Long = 0L
) {
    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(payloadSize)
        buf.putShort(opcode.toShort())
        buf.putShort(flags.toShort())
        buf.putLong(timestamp)
        // Bytes 16..127 remain zero-filled reserved fields
        return buf.array()
    }

    companion object {
        const val HEADER_SIZE = 128
        const val OPCODE_VIDEO_FRAME = 0
        const val OPCODE_CODEC_DATA = 1
        const val OPCODE_HEARTBEAT = 2
        const val OPCODE_HEARTBEAT_WITH_BODY = 5

        fun decode(bytes: ByteArray): CarPlayVideoHeader {
            require(bytes.size >= HEADER_SIZE) { "Video header requires 128 bytes" }
            val buf = ByteBuffer.wrap(bytes, 0, HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            return CarPlayVideoHeader(
                payloadSize = buf.int,
                opcode = buf.short.toInt() and 0xFFFF,
                flags = buf.short.toInt() and 0xFFFF,
                timestamp = buf.long
            )
        }

        /**
         * Builds an ISO/IEC 14496-15 AVCDecoderConfigurationRecord (avcC) from raw SPS and PPS
         * NAL units (without Annex-B start codes).
         */
        fun buildAvcC(sps: ByteArray, pps: ByteArray): ByteArray {
            require(sps.size >= 4) { "SPS must be at least 4 bytes" }
            val out = ByteArrayOutputStream(11 + sps.size + pps.size)
            out.write(0x01) // configurationVersion
            out.write(sps[1].toInt() and 0xFF) // AVCProfileIndication
            out.write(sps[2].toInt() and 0xFF) // profile_compatibility
            out.write(sps[3].toInt() and 0xFF) // AVCLevelIndication
            out.write(0xFF) // 6 bits reserved (1) + 2 bits lengthSizeMinusOne (3 => 4-byte NALU lengths)
            out.write(0xE1) // 3 bits reserved (1) + 5 bits numOfSequenceParameterSets (1)
            out.write((sps.size ushr 8) and 0xFF)
            out.write(sps.size and 0xFF)
            out.write(sps)
            out.write(0x01) // numOfPictureParameterSets
            out.write((pps.size ushr 8) and 0xFF)
            out.write(pps.size and 0xFF)
            out.write(pps)
            val profile = sps[1].toInt() and 0xFF
            if (profile != 66 && profile != 77 && profile != 88) {
                // High-family profiles append chroma format and bit depths (ISO/IEC 14496-15 5.3.3.1.2)
                val bits = ExpGolombReader(sps, startByte = 4)
                bits.readUe() // seq_parameter_set_id
                val chromaFormat = bits.readUe()
                if (chromaFormat == 3) bits.readBit() // separate_colour_plane_flag
                val lumaDepthMinus8 = bits.readUe()
                val chromaDepthMinus8 = bits.readUe()
                require(chromaFormat <= 3 && lumaDepthMinus8 <= 6 && chromaDepthMinus8 <= 6) { "Malformed SPS" }
                out.write(0xFC or chromaFormat)
                out.write(0xF8 or lumaDepthMinus8)
                out.write(0xF8 or chromaDepthMinus8)
                out.write(0x00) // numOfSequenceParameterSetExt
            }
            return out.toByteArray()
        }

        /** Reads unsigned Exp-Golomb values from a NAL unit, skipping emulation-prevention bytes. */
        private class ExpGolombReader(private val nal: ByteArray, startByte: Int) {
            private var pos = startByte
            private var bit = 7
            private var zeros = 0

            fun readBit(): Int {
                if (bit == 7 && zeros >= 2 && pos < nal.size && nal[pos] == 3.toByte()) {
                    pos++
                    zeros = 0
                }
                require(pos < nal.size) { "SPS too short" }
                val value = (nal[pos].toInt() ushr bit) and 1
                if (--bit < 0) {
                    zeros = if (nal[pos] == 0.toByte()) zeros + 1 else 0
                    pos++
                    bit = 7
                }
                return value
            }

            fun readUe(): Int {
                var leadingZeros = 0
                while (readBit() == 0) require(++leadingZeros <= 30) { "Malformed Exp-Golomb value" }
                var suffix = 0
                repeat(leadingZeros) { suffix = (suffix shl 1) or readBit() }
                return (1 shl leadingZeros) - 1 + suffix
            }
        }

        /**
         * Converts Annex-B bitstream (00 00 01 or 00 00 00 01 start codes) into AVCC
         * (4-byte big-endian length-prefixed NALUs) expected by CarPlay receivers.
         */
        fun annexBToAvcc(annexB: ByteArray): ByteArray {
            val nalus = splitAnnexBNalus(annexB)
            val out = ByteArrayOutputStream(annexB.size + nalus.size * 4)
            for (nalu in nalus) {
                val len = nalu.size
                out.write((len ushr 24) and 0xFF)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
                out.write(nalu)
            }
            return out.toByteArray()
        }

        fun splitAnnexBNalus(data: ByteArray): List<ByteArray> {
            val starts = mutableListOf<Pair<Int, Int>>() // (startCodeIndex, naluDataStart)
            var i = 0
            while (i + 2 < data.size) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                    if (data[i + 2] == 1.toByte()) {
                        starts.add(i to (i + 3))
                        i += 3
                        continue
                    } else if (i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                        starts.add(i to (i + 4))
                        i += 4
                        continue
                    }
                }
                i++
            }
            if (starts.isEmpty()) return emptyList()
            return starts.indices.mapNotNull { idx ->
                val from = starts[idx].second
                var to = if (idx + 1 < starts.size) starts[idx + 1].first else data.size
                // trailing_zero_8bits belong to the byte stream, not to the NAL unit
                while (to > from && data[to - 1] == 0.toByte()) to--
                if (to > from) data.copyOfRange(from, to) else null
            }
        }
    }
}
