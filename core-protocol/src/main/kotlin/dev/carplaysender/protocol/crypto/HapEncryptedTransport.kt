package dev.carplaysender.protocol.crypto

import dev.carplaysender.protocol.api.ByteStreamTransport
import java.io.IOException

/**
 * Wraps a raw TCP [ByteStreamTransport] with HAP ChaCha20-Poly1305 length-prefixed framing
 * (`[2B LE length][ciphertext][16B tag]`), used for AirPlay DataStream tunnels such as iAP2 over Wi-Fi.
 */
class HapEncryptedTransport(
    private val raw: ByteStreamTransport,
    private val crypto: HapEncryptedStream
) : ByteStreamTransport {
    private var readBuf = ByteArray(0)
    private var readPos = 0

    override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        while (readPos >= readBuf.size) {
            val lenBytes = readExact(2) ?: return -1
            val plainLen = (lenBytes[0].toInt() and 0xFF) or ((lenBytes[1].toInt() and 0xFF) shl 8)
            val block = readExact(plainLen + 16) ?: return -1
            readBuf = try {
                crypto.decryptBlock(lenBytes + block)
            } catch (e: Exception) {
                throw IOException("HAP stream decryption failed: ${e.message}", e)
            }
            readPos = 0
        }
        val available = readBuf.size - readPos
        val toCopy = minOf(available, length)
        System.arraycopy(readBuf, readPos, buffer, offset, toCopy)
        readPos += toCopy
        return toCopy
    }

    override suspend fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val plain = if (offset == 0 && length == buffer.size) buffer else buffer.copyOfRange(offset, offset + length)
        raw.write(crypto.encrypt(plain))
    }

    override suspend fun flush() = raw.flush()

    override fun close() = raw.close()

    private suspend fun readExact(count: Int): ByteArray? {
        val out = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val n = raw.read(out, filled, count - filled)
            if (n < 0) return if (filled == 0) null else throw IOException("Unexpected EOF in HAP stream")
            filled += n
        }
        return out
    }
}
