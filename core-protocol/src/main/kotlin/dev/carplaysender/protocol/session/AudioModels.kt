package dev.carplaysender.protocol.session

/** Codecs used on CarPlay real-time audio streams (types 100, 101 and 102). */
enum class AudioCodec { AAC_LC, OPUS, PCM }

/**
 * One CarPlay audio format bit from /info and SETUP.
 *
 * SETUP must carry exactly one bit; receivers compare by equality and fall back to noisy 44.1 kHz
 * stereo PCM on combined or unknown values.
 */
data class AudioFormatSpec(
    val bit: Long,
    val codec: AudioCodec,
    val sampleRate: Int,
    val channels: Int,
    /** Samples per RTP packet in this format bit's RTP clock. */
    val samplesPerPacket: Int
) {
    val frameDurationMs: Double get() = samplesPerPacket * 1000.0 / sampleRate

    companion object {
        // PCM 16-bit big-endian, interleaved. Packet sizes stay below 1452 bytes incl. 36 B overhead.
        val PCM_8K_MONO = AudioFormatSpec(0x4L, AudioCodec.PCM, 8_000, 1, 160)
        val PCM_8K_STEREO = AudioFormatSpec(0x8L, AudioCodec.PCM, 8_000, 2, 160)
        val PCM_16K_MONO = AudioFormatSpec(0x10L, AudioCodec.PCM, 16_000, 1, 320)
        val PCM_16K_STEREO = AudioFormatSpec(0x20L, AudioCodec.PCM, 16_000, 2, 320)
        val PCM_24K_MONO = AudioFormatSpec(0x40L, AudioCodec.PCM, 24_000, 1, 480)
        val PCM_24K_STEREO = AudioFormatSpec(0x80L, AudioCodec.PCM, 24_000, 2, 240)
        val PCM_32K_MONO = AudioFormatSpec(0x100L, AudioCodec.PCM, 32_000, 1, 320)
        val PCM_32K_STEREO = AudioFormatSpec(0x200L, AudioCodec.PCM, 32_000, 2, 320)
        val PCM_44K_MONO = AudioFormatSpec(0x400L, AudioCodec.PCM, 44_100, 1, 441)
        val PCM_44K_STEREO = AudioFormatSpec(0x800L, AudioCodec.PCM, 44_100, 2, 220)
        val PCM_48K_MONO = AudioFormatSpec(0x4000L, AudioCodec.PCM, 48_000, 1, 480)
        val PCM_48K_STEREO = AudioFormatSpec(0x8000L, AudioCodec.PCM, 48_000, 2, 240)

        // AAC-LC stereo, raw access units (1024 samples, no ADTS header).
        val AAC_LC_44K_STEREO = AudioFormatSpec(0x400000L, AudioCodec.AAC_LC, 44_100, 2, 1024)
        val AAC_LC_48K_STEREO = AudioFormatSpec(0x800000L, AudioCodec.AAC_LC, 48_000, 2, 1024)

        // Opus mono, 20 ms raw packets. RTP clock follows the format bit's sample rate.
        val OPUS_16K_MONO = AudioFormatSpec(0x10000000L, AudioCodec.OPUS, 16_000, 1, 320)
        val OPUS_24K_MONO = AudioFormatSpec(0x20000000L, AudioCodec.OPUS, 24_000, 1, 480)
        val OPUS_48K_MONO = AudioFormatSpec(0x40000000L, AudioCodec.OPUS, 48_000, 1, 960)

        val ALL: List<AudioFormatSpec> = listOf(
            PCM_8K_MONO, PCM_8K_STEREO,
            PCM_16K_MONO, PCM_16K_STEREO,
            PCM_24K_MONO, PCM_24K_STEREO,
            PCM_32K_MONO, PCM_32K_STEREO,
            PCM_44K_MONO, PCM_44K_STEREO,
            PCM_48K_MONO, PCM_48K_STEREO,
            AAC_LC_44K_STEREO, AAC_LC_48K_STEREO,
            OPUS_16K_MONO, OPUS_24K_MONO, OPUS_48K_MONO
        )

        val MEDIA_PREFERENCE: List<AudioFormatSpec> = listOf(
            AAC_LC_48K_STEREO, AAC_LC_44K_STEREO, PCM_48K_STEREO, PCM_44K_STEREO
        )

        val VOICE_PREFERENCE: List<AudioFormatSpec> = listOf(
            OPUS_48K_MONO, OPUS_24K_MONO, OPUS_16K_MONO,
            PCM_48K_MONO, PCM_24K_MONO, PCM_16K_MONO, PCM_8K_MONO
        )

        /** An iPhone uses 24 kHz for Siri, so that is what cars surely record for. */
        val SPEECH_PREFERENCE: List<AudioFormatSpec> = listOf(OPUS_24K_MONO) + (VOICE_PREFERENCE - OPUS_24K_MONO)

        fun fromBit(bit: Long): AudioFormatSpec? = ALL.firstOrNull { it.bit == bit }
    }
}

/** One entry from the head unit's /info audioFormats list. */
data class AudioFormatEntry(
    val type: Long,
    val audioType: String,
    val outputFormats: Long,
    val inputFormats: Long
)

/** One entry from the head unit's /info audioLatencies list. */
data class AudioLatencyEntry(
    val type: Long,
    val audioType: String?,
    val inputLatencyMicros: Long,
    val outputLatencyMicros: Long
)

/** Selected stream type and format for opening a CarPlay audio channel. */
data class AudioStreamChoice(
    val type: Long,
    val audioType: String,
    val format: AudioFormatSpec,
    val supportsMic: Boolean
)

/** Request parameters to open a CarPlay audio stream via RTSP SETUP. */
data class AudioStreamRequest(
    val type: Long,
    val audioType: String,
    val format: AudioFormatSpec,
    val audioLatencyMs: Int,
    /** Must be true ONLY for type 100 streams that want the car's microphone. */
    val wantMicrophone: Boolean = false,
    /** Tells cars that list `vocoderInfo` how good the speech is; some may insist on it. */
    val vocoderRate: Int? = null
)

/** Car-initiated mode transfer request received on the event channel (changeModes). */
data class ModeChangeRequest(val resources: List<ResourceTransfer>)

data class ResourceTransfer(
    val resourceId: Int,
    val transferType: Int,
    val transferPriority: Int
)

object CarPlayAudio {
    const val STREAM_MAIN = 100L
    const val STREAM_ALT = 101L
    const val STREAM_MEDIA = 102L

    const val TYPE_MEDIA = "media"
    const val TYPE_DEFAULT = "default"
    const val TYPE_ALERT = "alert"
    const val TYPE_TELEPHONY = "telephony"
    const val TYPE_SPEECH = "speechRecognition"
    const val TYPE_COMPATIBILITY = "compatibility"

    const val RESOURCE_SCREEN = 1
    const val RESOURCE_AUDIO = 2

    /** Nobody, for an app state such as a phone call that is not going on. */
    const val ENTITY_NONE = 0
    const val ENTITY_CONTROLLER = 1
    const val ENTITY_ACCESSORY = 2

    const val TRANSFER_TAKE = 1
    const val TRANSFER_UNTAKE = 2
    const val TRANSFER_BORROW = 3
    const val TRANSFER_UNBORROW = 4

    const val APP_STATE_SPEECH = 1
    const val APP_STATE_PHONE_CALL = 2
    const val APP_STATE_TURN_BY_TURN = 3

    const val SPEECH_NONE = -1
    const val SPEECH_SPEAKING = 1
    const val SPEECH_RECOGNIZING = 2

    /** The button was touched. A short press ends here: on a Mini it starts the car's own voice control. */
    const val SIRI_PREPARE = 1
    const val SIRI_BUTTON_DOWN = 2
    const val SIRI_BUTTON_UP = 3
}
