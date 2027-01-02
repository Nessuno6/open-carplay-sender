package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.crypto.CryptoPrimitives
import dev.carplaysender.protocol.crypto.SessionKeys

/**
 * Opens a car's microphone packets. The usual way is that of [AudioPacketCodec], but a Mini sends packets that
 * do not open like that. So until one opens, this tries every way that is likely. The tag in each packet
 * proves a way right, and sound that is not encrypted is known by how Opus packets begin.
 *
 * @param otherIds streams opened before this one on the same connection, whose keys the car may still use
 */
class MicrophoneOpener(
    sharedSecret: ByteArray,
    connectionId: Long,
    otherIds: List<Long> = emptyList(),
    private val codec: AudioCodec = AudioCodec.OPUS,
    /** Called once it is certain how the car signs, with whether that covers the whole header. */
    private val onSigned: (Boolean) -> Unit = {},
    private val log: (String) -> Unit = {}
) {
    private enum class Nonce(val tail: Int) { TAIL(8), TAIL_FIRST(8), TAIL_REVERSED(8), SEQUENCE(0), INDEX(0) }
    private enum class Signed(val range: IntRange?) { TIME_AND_SOURCE(4..11), HEADER(0..11), NOTHING(null) }
    private class Key(val name: String, val bytes: ByteArray)
    private class Way(val key: Key, val signed: Signed, val nonce: Nonce)

    private val usual = Way(Key("input key", SessionKeys.mediaInput(sharedSecret, connectionId)), Signed.TIME_AND_SOURCE, Nonce.TAIL)
    private val ways by lazy {
        val salts = (listOf(connectionId) + otherIds).distinct().mapIndexed { i, id ->
            (if (i == 0) "" else ", earlier stream $i") to java.lang.Long.toUnsignedString(id)
        } + listOf(", no stream" to "", ", stream 0" to "0")
        val keys = salts.flatMap { (note, id) ->
            listOf("input key$note" to SessionKeys.INPUT, "output key$note" to SessionKeys.OUTPUT)
                .map { (name, info) -> Key(name, SessionKeys.dataStream(sharedSecret, id, info)) }
        }
        keys.flatMap { key -> Signed.entries.flatMap { signed -> Nonce.entries.map { Way(key, signed, it) } } }
    }
    private var found: Way? = usual
    private var proven = false
    private var plain = false

    // What the unreadable ones look like.
    private var unread = 0
    private var opusInARow = 0
    private var likeOpus = 0
    private var counting = 0
    private var inOrder = 0
    private var sizes = Int.MAX_VALUE to 0
    private var firstSequence = 0
    private var last: Seen? = null

    private class Seen(val sequence: Int, val timestamp: Int, val tail: Long)

    /** Null if the packet cannot be read. */
    fun open(packet: ByteArray, length: Int): OpenedAudioPacket? {
        val header = AudioPacketCodec.readHeader(packet, length) ?: return null
        if (plain) return header.opened(packet.copyOfRange(header.end, length))
        found?.let { way -> tryOpen(way, header, packet, length)?.let {
            if (!proven) onSigned(way.signed == Signed.HEADER)
            proven = true
            return header.opened(it)
        } }
        if (proven) return null // a damaged one, not another way
        return search(header, packet, length)
    }

    private fun search(header: AudioPacketCodec.Header, packet: ByteArray, length: Int): OpenedAudioPacket? {
        if (unread == 0) firstSequence = header.sequence
        if (unread < SEARCHED_PACKETS) for (way in ways) {
            val payload = tryOpen(way, header, packet, length) ?: continue
            found = way
            proven = true
            onSigned(way.signed == Signed.HEADER)
            log("The car's microphone opens with its ${way.key.name}, signed ${way.signed}, nonce ${way.nonce}")
            return header.opened(payload)
        }
        look(header, packet, length)
        // Encrypted packets end with a number that counts up, and random bytes do not look like Opus for long.
        if (codec == AudioCodec.OPUS && opusInARow >= PLAIN_AFTER && counting == 0) {
            plain = true
            log("The car's microphone is not encrypted")
            return header.opened(packet.copyOfRange(header.end, length))
        }
        if (unread == REPORT_AFTER) {
            log(
                "$unread unreadable microphone packets: ${sizes.first} to ${sizes.second} B, header ${header.end} B, " +
                    "$inOrder in order, $counting count up at the end, $likeOpus begin like Opus, last timestamp ${header.timestamp}"
            )
        }
        return null
    }

    private fun look(header: AudioPacketCodec.Header, packet: ByteArray, length: Int) {
        unread++
        val opus = length > header.end && isSpeechOpus(packet[header.end].toInt())
        if (opus) likeOpus++
        opusInARow = if (opus) opusInARow + 1 else 0
        sizes = minOf(sizes.first, length) to maxOf(sizes.second, length)
        val tail = if (length >= header.end + 8) number(packet, length - 8) else 0
        last?.let {
            val steps = (header.sequence - it.sequence) and 0xFFFF
            if (steps == 1) inOrder++
            if (steps in 1..MOST_LOST && tail - it.tail == steps.toLong()) counting++
        }
        last = Seen(header.sequence, header.timestamp, tail)
    }

    private fun tryOpen(way: Way, header: AudioPacketCodec.Header, packet: ByteArray, length: Int): ByteArray? {
        val end = length - way.nonce.tail
        if (end - header.end < AudioPacketCodec.TAG_BYTES) return null
        val nonce = ByteArray(12)
        when (way.nonce) {
            Nonce.TAIL -> System.arraycopy(packet, end, nonce, 4, 8)
            Nonce.TAIL_FIRST -> System.arraycopy(packet, end, nonce, 0, 8)
            Nonce.TAIL_REVERSED -> for (i in 0 until 8) nonce[4 + i] = packet[length - 1 - i]
            Nonce.SEQUENCE -> write(header.sequence, nonce)
            Nonce.INDEX -> write((header.sequence - firstSequence) and 0xFFFF, nonce)
        }
        val signed = way.signed.range?.let { packet.copyOfRange(it.first, it.last + 1) } ?: ByteArray(0)
        return try {
            CryptoPrimitives.chacha20Poly1305Decrypt(way.key.bytes, nonce, packet.copyOfRange(header.end, end), signed)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun write(number: Int, nonce: ByteArray) {
        for (i in 0 until 4) nonce[4 + i] = (number shr (8 * i)).toByte()
    }

    private fun number(packet: ByteArray, at: Int): Long = (7 downTo 0).fold(0L) { sum, i -> (sum shl 8) or (packet[at + i].toLong() and 0xFF) }

    private companion object {
        const val SEARCHED_PACKETS = 4
        /** The chance that random bytes pass for this many Opus packets is one in some hundred million. */
        const val PLAIN_AFTER = 6
        const val REPORT_AFTER = 25
        const val MOST_LOST = 8
        /** Opus modes with 20 ms frames. */
        val SPEECH_MODES = setOf(1, 5, 9, 13, 15, 19, 23, 27, 31)

        /** Opus begins with the mode, whether it is stereo, and how many frames follow: here one, and mono. */
        fun isSpeechOpus(first: Int) = first and 0x07 == 0 && ((first and 0xFF) shr 3) in SPEECH_MODES
    }
}
