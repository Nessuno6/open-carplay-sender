package dev.carplaysender.transport

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import dev.carplaysender.protocol.session.AudioCodec
import dev.carplaysender.protocol.session.AudioFormatSpec
import dev.carplaysender.protocol.session.AudioPacketCodec
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Encodes 16-bit little-endian PCM into bare CarPlay audio frames (raw AAC-LC access units,
 * raw 20 ms Opus packets, or big-endian PCM chunks) for one [AudioFormatSpec].
 *
 * Not thread-safe; call [encode] and [close] from the same audio thread.
 */
class AudioFrameEncoder(
    val format: AudioFormatSpec,
    private val onFrame: (ByteArray) -> Unit
) : AutoCloseable {
    private val frameBytes = format.samplesPerPacket * format.channels * 2
    private val pending = ByteArray(frameBytes)
    private var pendingSize = 0
    private val codec: MediaCodec?
    private val bufferInfo = MediaCodec.BufferInfo()
    private var presentationUs = 0L
    private var closed = false

    init {
        codec = when (format.codec) {
            AudioCodec.PCM -> null
            AudioCodec.AAC_LC -> createAacEncoder(format)
            AudioCodec.OPUS -> createOpusEncoder(format)
        }
    }

    /** Feeds 16-bit LE PCM samples; emits zero or more complete encoded frames via [onFrame]. */
    fun encode(pcmLe: ByteArray, offset: Int = 0, length: Int = pcmLe.size - offset) {
        if (closed || length <= 0) return
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val need = frameBytes - pendingSize
            val copy = minOf(need, end - pos)
            System.arraycopy(pcmLe, pos, pending, pendingSize, copy)
            pendingSize += copy
            pos += copy
            if (pendingSize == frameBytes) {
                encodeFrame(pending)
                pendingSize = 0
            }
        }
    }

    private fun encodeFrame(framePcmLe: ByteArray) {
        val enc = codec
        if (enc == null) {
            onFrame(AudioPacketCodec.swapEndian16(framePcmLe))
            return
        }
        // Drain any completed frames first so output back-pressure never stalls dequeueInputBuffer.
        drain(enc)
        val inputIndex = enc.dequeueInputBuffer(TIMEOUT_US)
        if (inputIndex >= 0) {
            val inputBuffer = enc.getInputBuffer(inputIndex)
            if (inputBuffer != null) {
                inputBuffer.clear()
                inputBuffer.put(framePcmLe)
                enc.queueInputBuffer(inputIndex, 0, framePcmLe.size, presentationUs, 0)
                presentationUs += (format.samplesPerPacket * 1_000_000L) / format.sampleRate
            }
        }
        drain(enc)
    }

    private fun drain(enc: MediaCodec) {
        while (true) {
            val outIndex = enc.dequeueOutputBuffer(bufferInfo, 0)
            when {
                outIndex >= 0 -> {
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (!isConfig && bufferInfo.size > 0) {
                        val outBuf = enc.getOutputBuffer(outIndex)
                        if (outBuf != null) {
                            val bytes = ByteArray(bufferInfo.size)
                            outBuf.position(bufferInfo.offset)
                            outBuf.get(bytes)
                            // DiPlay skips Opus payloads shorter than 4 bytes (DTX/empty frames).
                            if (format.codec != AudioCodec.OPUS || bytes.size >= 4) {
                                onFrame(bytes)
                            }
                        }
                    }
                    enc.releaseOutputBuffer(outIndex, false)
                }
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                else -> return
            }
        }
    }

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

        /**
         * Builds one inaudible (-80 dBFS) low-frequency (100 Hz, integer cycles per 20 ms frame)
         * PCM frame that keeps Android's Opus encoder above DTX (>= 4 bytes per packet) while
         * staying cleanly in SILK/speech mode so transitions into real speech never click.
         */
        fun quietKeepAlivePcm(format: AudioFormatSpec): ByteArray {
            val samples = format.samplesPerPacket
            val bytes = ByteArray(samples * format.channels * 2)
            // Exact integer cycles (2 cycles per 20 ms = 100 Hz) ensures zero phase discontinuity across frames.
            val cycles = 2.0
            var off = 0
            for (n in 0 until samples) {
                val sample = kotlin.math.round(3.0 * kotlin.math.sin(2.0 * Math.PI * cycles * n / samples)).toInt()
                for (c in 0 until format.channels) {
                    bytes[off++] = (sample and 0xFF).toByte()
                    bytes[off++] = ((sample ushr 8) and 0xFF).toByte()
                }
            }
            return bytes
        }

        private fun createAacEncoder(format: AudioFormatSpec): MediaCodec {
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, format.sampleRate, format.channels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                enc.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                return enc
            } catch (e: Exception) {
                runCatching { enc.release() }
                throw IOException("Could not start AAC-LC encoder (${format.sampleRate}Hz ${format.channels}ch)", e)
            }
        }

        private fun createOpusEncoder(format: AudioFormatSpec): MediaCodec {
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            try {
                val bitrate = if (format.sampleRate >= 48_000) 64_000 else 32_000
                val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, format.sampleRate, format.channels).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8_192)
                }
                enc.configure(mf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                return enc
            } catch (e: Exception) {
                runCatching { enc.release() }
                throw IOException("Could not start Opus encoder (${format.sampleRate}Hz ${format.channels}ch)", e)
            }
        }
    }
}
