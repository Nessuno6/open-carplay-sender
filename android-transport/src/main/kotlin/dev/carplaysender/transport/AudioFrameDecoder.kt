package dev.carplaysender.transport

import android.media.MediaCodec
import android.media.MediaFormat
import dev.carplaysender.protocol.session.AudioCodec
import dev.carplaysender.protocol.session.AudioFormatSpec
import dev.carplaysender.protocol.session.AudioPacketCodec
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes car microphone packets (raw Opus frames or big-endian PCM16) into 16-bit little-endian
 * PCM suitable for feeding Android's [android.media.AudioTrack] injector.
 */
class AudioFrameDecoder(
    val format: AudioFormatSpec,
    private val onPcm: (ByteArray) -> Unit
) : AutoCloseable {
    /** Sample rate of the decoded PCM: Android's Opus decoder always outputs 48 kHz. */
    val outputSampleRate: Int = if (format.codec == AudioCodec.OPUS) 48_000 else format.sampleRate

    private val codec: MediaCodec?
    private val bufferInfo = MediaCodec.BufferInfo()
    private var presentationUs = 0L
    private var closed = false

    init {
        codec = when (format.codec) {
            AudioCodec.PCM -> null
            AudioCodec.OPUS -> createOpusDecoder(format)
            AudioCodec.AAC_LC -> throw IllegalArgumentException("AAC-LC is not used for car microphone uplink")
        }
    }

    @Synchronized
    fun decode(payload: ByteArray) {
        if (closed || payload.isEmpty()) return
        val dec = codec
        if (dec == null) {
            if ((payload.size and 1) == 0) onPcm(AudioPacketCodec.swapEndian16(payload))
            return
        }
        val inputIndex = dec.dequeueInputBuffer(TIMEOUT_US)
        if (inputIndex >= 0) {
            val inputBuffer = dec.getInputBuffer(inputIndex)
            if (inputBuffer != null) {
                inputBuffer.clear()
                // A packet too large for the decoder is none of sound; the buffer has to go back all the same.
                val size = if (payload.size <= inputBuffer.remaining()) payload.size else 0
                inputBuffer.put(payload, 0, size)
                dec.queueInputBuffer(inputIndex, 0, size, presentationUs, 0)
                presentationUs += 20_000L
            }
        }
        drain(dec)
    }

    private fun drain(dec: MediaCodec) {
        while (true) {
            val outIndex = dec.dequeueOutputBuffer(bufferInfo, 0)
            when {
                outIndex >= 0 -> {
                    if (bufferInfo.size > 0) {
                        val outBuf = dec.getOutputBuffer(outIndex)
                        if (outBuf != null) {
                            val bytes = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.get(bytes)
                            onPcm(bytes)
                        }
                    }
                    dec.releaseOutputBuffer(outIndex, false)
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                else -> return
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        codec?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
    }

    companion object {
        private const val TIMEOUT_US = 10_000L

        private fun createOpusDecoder(format: AudioFormatSpec): MediaCodec {
            val dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            try {
                val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, format.channels).apply {
                    setByteBuffer("csd-0", buildOpusHead(format.channels, 48_000))
                    setByteBuffer("csd-1", longBuffer(0L))
                    setByteBuffer("csd-2", longBuffer(80_000_000L))
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
                }
                dec.configure(mf, null, null, 0)
                dec.start()
                return dec
            } catch (e: Exception) {
                runCatching { dec.release() }
                throw IOException("Could not start Opus decoder (${format.channels}ch)", e)
            }
        }

        private fun buildOpusHead(channels: Int, sampleRate: Int): ByteBuffer =
            ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".toByteArray(Charsets.US_ASCII))
                .put(1.toByte()) // version
                .put(channels.toByte())
                .putShort(0) // pre-skip
                .putInt(sampleRate)
                .putShort(0) // output gain
                .put(0.toByte()) // channel mapping family
                .apply { flip() }

        private fun longBuffer(value: Long): ByteBuffer =
            ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).apply { flip() }
    }
}
