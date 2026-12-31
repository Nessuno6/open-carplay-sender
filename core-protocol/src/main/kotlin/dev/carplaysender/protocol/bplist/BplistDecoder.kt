package dev.carplaysender.protocol.bplist

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Apple Binary Property List (bplist00) decoder with bounds and recursion safety.
 */
object BplistDecoder {
    private const val MAX_DEPTH = 64
    /** Caps on the expanded result: shared references let a tiny file describe a huge tree. */
    private const val MAX_EXPANDED_OBJECTS = 1_000_000L
    private const val MAX_EXPANDED_BYTES = 64L * 1024 * 1024

    fun decode(bytes: ByteArray): PlistValue {
        require(bytes.size >= 40) { "bplist00 too short: ${bytes.size} bytes" }
        val header = String(bytes, 0, 8, StandardCharsets.US_ASCII)
        require(header == "bplist00") { "Invalid bplist header: '$header'" }

        val trailer = ByteBuffer.wrap(bytes, bytes.size - 32, 32).order(ByteOrder.BIG_ENDIAN)
        trailer.position(trailer.position() + 6)
        val offsetIntSize = trailer.get().toInt() and 0xFF
        val objectRefSize = trailer.get().toInt() and 0xFF
        val numObjects = trailer.long
        val topObject = trailer.long
        val offsetTableOffset = trailer.long

        require(offsetIntSize in 1..8) { "Invalid offsetIntSize: $offsetIntSize" }
        require(objectRefSize in 1..8) { "Invalid objectRefSize: $objectRefSize" }
        require(numObjects in 1..1_000_000) { "Invalid numObjects: $numObjects" }
        require(topObject in 0 until numObjects) { "Invalid topObject: $topObject" }
        require(offsetTableOffset >= 8 && offsetTableOffset <= bytes.size - 32 - numObjects * offsetIntSize) {
            "Offset table out of bounds"
        }

        val offsets = LongArray(numObjects.toInt()) { idx ->
            readUnsignedBE(bytes, (offsetTableOffset + idx * offsetIntSize).toInt(), offsetIntSize)
        }

        val ctx = DecodeContext(bytes, offsets, objectRefSize, offsetTableOffset.toInt())
        return ctx.readObject(topObject, 0)
    }

    private class DecodeContext(
        private val data: ByteArray,
        private val offsets: LongArray,
        private val refSize: Int,
        private val objectRegionEnd: Int
    ) {
        private var expandedObjects = 0L
        private var expandedBytes = 0L

        fun readObject(index: Long, depth: Int): PlistValue {
            require(depth <= MAX_DEPTH) { "bplist max nesting depth exceeded" }
            require(index >= 0 && index < offsets.size) { "Object index out of bounds: $index" }
            val offset = offsets[index.toInt()]
            require(offset >= 8 && offset < objectRegionEnd) { "Object offset out of bounds: $offset" }
            val pos = offset.toInt()

            val marker = data[pos].toInt() and 0xFF
            val high = marker and 0xF0
            val low = marker and 0x0F

            return when (high) {
                0x00 -> when (low) {
                    0x00 -> PlistValue.PNull
                    0x08 -> PlistValue.PBool(false)
                    0x09 -> PlistValue.PBool(true)
                    else -> throw IllegalArgumentException("Unsupported primitive marker: 0x${marker.toString(16)}")
                }
                0x10 -> {
                    val byteCount = 1 shl low
                    require(low <= 4) { "Unsupported int size: $byteCount" }
                    // Apple writes unsigned values above Long.MAX_VALUE as 16 bytes; keep the low 64 bits
                    val raw = if (low == 4) readUnsignedBE(data, pos + 9, 8) else readUnsignedBE(data, pos + 1, byteCount)
                    // 8-byte integers in bplist00 are signed two's complement; 1/2/4-byte are unsigned
                    PlistValue.PInt(raw)
                }
                0x20 -> {
                    val byteCount = 1 shl low
                    val value = when (byteCount) {
                        4 -> java.lang.Float.intBitsToFloat(readUnsignedBE(data, pos + 1, 4).toInt()).toDouble()
                        8 -> java.lang.Double.longBitsToDouble(readUnsignedBE(data, pos + 1, 8))
                        else -> throw IllegalArgumentException("Unsupported real size: $byteCount")
                    }
                    PlistValue.PReal(value)
                }
                0x30 -> {
                    require(low == 3) { "Date must be 8-byte float (0x33)" }
                    val secs = java.lang.Double.longBitsToDouble(readUnsignedBE(data, pos + 1, 8))
                    PlistValue.PDate(secs)
                }
                0x40 -> {
                    val (count, payloadStart) = readLength(pos, low, 1)
                    chargeBytes(count)
                    PlistValue.PData(data.copyOfRange(payloadStart, payloadStart + count))
                }
                0x50 -> {
                    val (count, payloadStart) = readLength(pos, low, 1)
                    chargeBytes(count)
                    PlistValue.PString(String(data, payloadStart, count, StandardCharsets.US_ASCII))
                }
                0x60 -> {
                    val (count, payloadStart) = readLength(pos, low, 2)
                    chargeBytes(count * 2)
                    PlistValue.PString(String(data, payloadStart, count * 2, StandardCharsets.UTF_16BE))
                }
                0x80 -> {
                    val byteCount = low + 1
                    require(byteCount <= 8) { "Unsupported UID size: $byteCount" }
                    PlistValue.PUid(readUnsignedBE(data, pos + 1, byteCount))
                }
                0xA0 -> {
                    val (count, refsStart) = readLength(pos, low, refSize)
                    chargeObjects(count)
                    val items = List(count) { i ->
                        val ref = readUnsignedBE(data, refsStart + i * refSize, refSize)
                        readObject(ref, depth + 1)
                    }
                    PlistValue.PArray(items)
                }
                0xD0 -> {
                    val (count, refsStart) = readLength(pos, low, 2 * refSize)
                    chargeObjects(2 * count)
                    val map = LinkedHashMap<String, PlistValue>(count)
                    for (i in 0 until count) {
                        val keyRef = readUnsignedBE(data, refsStart + i * refSize, refSize)
                        val valRef = readUnsignedBE(data, refsStart + (count + i) * refSize, refSize)
                        val keyObj = readObject(keyRef, depth + 1) as? PlistValue.PString
                            ?: throw IllegalArgumentException("Dictionary key is not a string")
                        map[keyObj.value] = readObject(valRef, depth + 1)
                    }
                    PlistValue.PDict(map)
                }
                else -> throw IllegalArgumentException("Unknown bplist object marker: 0x${marker.toString(16)}")
            }
        }

        private fun chargeObjects(count: Int) {
            expandedObjects += count
            require(expandedObjects <= MAX_EXPANDED_OBJECTS) { "bplist expands to too many objects" }
        }

        private fun chargeBytes(count: Int) {
            expandedBytes += count
            require(expandedBytes <= MAX_EXPANDED_BYTES) { "bplist expands to too many bytes" }
        }

        /** Returns (element count, payload start), guaranteeing the payload lies in the object region. */
        private fun readLength(markerPos: Int, low: Int, elementSize: Int): Pair<Int, Int> {
            val count: Long
            val payloadStart: Int
            if (low != 0x0F) {
                count = low.toLong()
                payloadStart = markerPos + 1
            } else {
                val intMarker = readUnsignedBE(data, markerPos + 1, 1).toInt()
                require((intMarker and 0xF0) == 0x10) { "Extended length must be int marker" }
                require((intMarker and 0x0F) <= 3) { "Unsupported extended length size" }
                val byteCount = 1 shl (intMarker and 0x0F)
                count = readUnsignedBE(data, markerPos + 2, byteCount)
                payloadStart = markerPos + 2 + byteCount
            }
            require(count >= 0 && count <= (objectRegionEnd - payloadStart) / elementSize && payloadStart <= objectRegionEnd) {
                "Object length out of bounds: $count"
            }
            return count.toInt() to payloadStart
        }
    }

    private fun readUnsignedBE(data: ByteArray, offset: Int, byteCount: Int): Long {
        require(offset >= 0 && offset + byteCount <= data.size) { "Read out of bounds" }
        var result = 0L
        for (i in 0 until byteCount) {
            result = (result shl 8) or (data[offset + i].toLong() and 0xFFL)
        }
        return result
    }
}
