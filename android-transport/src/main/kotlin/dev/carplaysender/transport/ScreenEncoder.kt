package dev.carplaysender.transport

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.rtsp.CarPlayVideoHeader
import dev.carplaysender.protocol.session.VideoStream
import java.io.IOException
import java.nio.ByteBuffer

/** Hardware H.264 encoder fed by [surface]; its output goes straight to a [VideoStream]. */
class ScreenEncoder(display: DisplayConfig, private val video: VideoStream, private val onError: (Exception) -> Unit) : AutoCloseable {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MIME)
    private val thread = HandlerThread("screen-encoder").apply { start() }
    @Volatile private var closed = false

    /** Picture size actually encoded: the display's, or smaller if the hardware cannot do that. */
    val size: Size
    val surface: Surface

    init {
        var created: Surface? = null
        try {
            val fps = display.maxFps.coerceAtMost(60)
            size = supportedSize(codec.codecInfo.getCapabilitiesForType(MIME).videoCapabilities!!, display)
            val format = MediaFormat.createVideoFormat(MIME, size.width, size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                val bits = size.width.toLong() * size.height * fps * BITS_PER_PIXEL
                setInteger(MediaFormat.KEY_BIT_RATE, bits.toInt().coerceIn(2_000_000, 16_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, fps.toFloat())
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                setInteger(MediaFormat.KEY_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                // A static screen produces no input; repeat it so the head unit always has a recent frame.
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000)
            }
            codec.setCallback(Callback(), Handler(thread.looper))
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            created = codec.createInputSurface()
            codec.start()
            surface = created
        } catch (e: Exception) {
            codec.release()
            created?.release()
            thread.quitSafely()
            throw IOException("No usable H.264 encoder for ${display.widthPixels}x${display.heightPixels}", e)
        }
    }

    fun requestKeyFrame() {
        // Can race with close(); a codec that is gone needs no keyframe.
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    /** Starts the picture over, for a car that shows CarPlay again. */
    fun restartPicture() {
        video.repeatConfig()
        requestKeyFrame()
    }

    override fun close() {
        closed = true
        runCatching { codec.stop() }
        codec.release()
        surface.release()
        thread.quitSafely()
    }

    private inner class Callback : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            val sps = parameterSet(format, "csd-0")
            val pps = parameterSet(format, "csd-1")
            if (sps == null || pps == null) onError(IOException("Encoder produced no parameter sets")) else video.submitConfig(sps, pps)
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            handOver({ closed }, onError, release = { codec.releaseOutputBuffer(index, false) }) {
                // Parameter sets were already taken from the output format.
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                    val frame = ByteArray(info.size)
                    val buffer = codec.getOutputBuffer(index) ?: throw IOException("The encoder gave no data for a frame")
                    buffer.position(info.offset)
                    buffer.get(frame)
                    video.submitFrame(frame, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                }
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = onError(e)
    }

    private fun parameterSet(format: MediaFormat, key: String): ByteArray? {
        val buffer: ByteBuffer = format.getByteBuffer(key)?.duplicate() ?: return null
        val bytes = ByteArray(buffer.remaining()).also(buffer::get)
        return CarPlayVideoHeader.splitAnnexBNalus(bytes).firstOrNull()
    }

    private companion object {
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        const val BITS_PER_PIXEL = 0.06

        fun supportedSize(caps: MediaCodecInfo.VideoCapabilities, display: DisplayConfig): Size {
            val (width, height) = encoderSize(
                display.widthPixels, display.heightPixels, caps.widthAlignment, caps.heightAlignment, caps::isSizeSupported
            ) ?: throw IOException("Unsupported display size")
            return Size(width, height)
        }
    }
}
