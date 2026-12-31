package dev.carplaysender.protocol.bplist

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Apple Binary Property List (bplist00) encoder.
 * Follows CFBinaryPList.c rules including mandatory 8-byte encoding for negative integers
 * and automatic ASCII vs UTF-16BE string selection.
 */
object BplistEncoder {
    private val MAGIC = "bplist00".toByteArray(StandardCharsets.US_ASCII)

    fun encode(root: PlistValue): ByteArray {
        val objects = mutableListOf<PlistValue>()
        val identityToIndex = java.util.IdentityHashMap<PlistValue, Int>()

        // Pre-order flatten; keys in PDict become PString objects in the object table.
        val dictKeyNodes = java.util.IdentityHashMap<PlistValue.PDict, List<PlistValue.PString>>()
        fun collect(node: PlistValue) {
            if (identityToIndex.containsKey(node)) return
            identityToIndex[node] = objects.size
            objects.add(node)
            when (node) {
                is PlistValue.PArray -> node.items.forEach(::collect)
                is PlistValue.PDict -> {
                    val keyNodes = node.entries.keys.map { PlistValue.PString(it) }
                    dictKeyNodes[node] = keyNodes
                    keyNodes.forEach(::collect)
                    node.entries.values.forEach(::collect)
                }
                else -> Unit
            }
        }
        collect(root)

        val numObjects = objects.size
        val objectRefSize = minUnsignedBytes(numObjects.toLong())

        val out = ByteArrayOutputStream()
        out.write(MAGIC)

        val offsets = LongArray(numObjects)
        for (i in 0 until numObjects) {
            offsets[i] = out.size().toLong()
            writeObject(out, objects[i], identityToIndex, dictKeyNodes, objectRefSize)
        }

        val offsetTableOffset = out.size().toLong()
        val offsetIntSize = minUnsignedBytes(offsetTableOffset)

        for (offset in offsets) {
            writeUnsignedBE(out, offset, offsetIntSize)
        }

        // 32-byte trailer
        val trailer = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
        trailer.put(ByteArray(6)) // unused
        trailer.put(offsetIntSize.toByte())
        trailer.put(objectRefSize.toByte())
        trailer.putLong(numObjects.toLong())
        trailer.putLong(0L) // topObject index
        trailer.putLong(offsetTableOffset)
        out.write(trailer.array())

        return out.toByteArray()
    }

    private fun writeObject(
        out: ByteArrayOutputStream,
        obj: PlistValue,
        indices: java.util.IdentityHashMap<PlistValue, Int>,
        dictKeyNodes: java.util.IdentityHashMap<PlistValue.PDict, List<PlistValue.PString>>,
        refSize: Int
    ) {
        when (obj) {
            PlistValue.PNull -> out.write(0x00)
            is PlistValue.PBool -> out.write(if (obj.value) 0x09 else 0x08)
            is PlistValue.PInt -> writeInt(out, obj.value)
            is PlistValue.PReal -> {
                out.write(0x23) // 8-byte IEEE-754 double
                writeUnsignedBE(out, java.lang.Double.doubleToRawLongBits(obj.value), 8)
            }
            is PlistValue.PDate -> {
                out.write(0x33)
                writeUnsignedBE(out, java.lang.Double.doubleToRawLongBits(obj.appleEpochSeconds), 8)
            }
            is PlistValue.PData -> {
                writeTagAndLength(out, 0x40, obj.bytes.size)
                out.write(obj.bytes)
            }
            is PlistValue.PString -> {
                val isAscii = obj.value.all { it.code in 0..127 }
                if (isAscii) {
                    val bytes = obj.value.toByteArray(StandardCharsets.US_ASCII)
                    writeTagAndLength(out, 0x50, bytes.size)
                    out.write(bytes)
                } else {
                    val bytes = obj.value.toByteArray(StandardCharsets.UTF_16BE)
                    writeTagAndLength(out, 0x60, bytes.size / 2)
                    out.write(bytes)
                }
            }
            is PlistValue.PUid -> {
                val byteCount = minUnsignedBytes(obj.value).coerceIn(1, 8)
                out.write(0x80 or (byteCount - 1))
                writeUnsignedBE(out, obj.value, byteCount)
            }
            is PlistValue.PArray -> {
                writeTagAndLength(out, 0xA0, obj.items.size)
                for (item in obj.items) {
                    writeUnsignedBE(out, indices.getValue(item).toLong(), refSize)
                }
            }
            is PlistValue.PDict -> {
                val keyNodes = dictKeyNodes.getValue(obj)
                writeTagAndLength(out, 0xD0, keyNodes.size)
                for (k in keyNodes) {
                    writeUnsignedBE(out, indices.getValue(k).toLong(), refSize)
                }
                for (v in obj.entries.values) {
                    writeUnsignedBE(out, indices.getValue(v).toLong(), refSize)
                }
            }
        }
    }

    private fun writeTagAndLength(out: ByteArrayOutputStream, highNibble: Int, count: Int) {
        if (count < 15) {
            out.write(highNibble or count)
        } else {
            out.write(highNibble or 0x0F)
            writeInt(out, count.toLong())
        }
    }

    private fun writeInt(out: ByteArrayOutputStream, value: Long) {
        if (value < 0) {
            // Apple bplist00 spec mandates 8-byte signed BE for negative integers
            out.write(0x13)
            writeUnsignedBE(out, value, 8)
            return
        }
        val (pow, bytes) = when {
            value <= 0xFFL -> 0 to 1
            value <= 0xFFFFL -> 1 to 2
            value <= 0xFFFFFFFFL -> 2 to 4
            else -> 3 to 8
        }
        out.write(0x10 or pow)
        writeUnsignedBE(out, value, bytes)
    }

    private fun minUnsignedBytes(value: Long): Int = when {
        value <= 0xFFL -> 1
        value <= 0xFFFFL -> 2
        value <= 0xFFFFFFFFL -> 4
        else -> 8
    }

    private fun writeUnsignedBE(out: ByteArrayOutputStream, value: Long, byteCount: Int) {
        for (shift in (byteCount - 1) * 8 downTo 0 step 8) {
            out.write(((value ushr shift) and 0xFFL).toInt())
        }
    }
}
