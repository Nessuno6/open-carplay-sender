package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.DisplayConfig
import dev.carplaysender.protocol.bplist.PlistValue
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.hid.HidParsedDescriptor
import dev.carplaysender.protocol.hid.HidReportParser

/** Identity and capability fields returned by an unauthenticated pre-pairing GET /info. */
data class ReceiverIdentityInfo(
    val name: String,
    val deviceId: String,
    val model: String,
    val sourceVersion: String,
    val features: Long,
    val statusFlags: Long = 0L
)

/** The parts of the head unit's GET /info response this sender uses. */
class ReceiverInfo(
    val name: String,
    val deviceId: String,
    val model: String,
    val sourceVersion: String,
    val features: Long,
    val mainDisplay: DisplayConfig,
    private val hidDevices: Map<String, HidParsedDescriptor>,
    /** Input devices whose descriptor could not be parsed, for the log. */
    val rejectedHidDevices: List<String>,
    val audioFormats: List<AudioFormatEntry> = emptyList(),
    val audioLatencies: List<AudioLatencyEntry> = emptyList(),
    val keepAliveSendStatsAsBody: Boolean = false,
    val keepAliveLowPower: Boolean = false,
    val extendedFeatures: Set<String> = emptySet(),
    /** What the car calls its own screen, such as MINI, and its picture. */
    val carLabel: String? = null,
    val carIcon: ByteArray? = null,
    /**
     * Whether the video has to stop while the car shows its own screen, and start over on a new stream afterwards,
     * as an iPhone does. Only for the receivers that seem to need it, an Ottocast CPA-300 and a BYD Sealion 7, whose
     * picture did not come back otherwise. Other cars work without.
     */
    val stopsHiddenVideo: Boolean = false
) {
    /**
     * Whether speech packets (types 100 and 101) are signed with their whole header, until the car's microphone
     * shows it. A Mini (AirPlay 280) and a BYD (450) sign theirs so. A newer receiver (950) does not.
     */
    val signsWholeHeader: Boolean get() = isOlder(sourceVersion)

    /**
     * Whether navigation and the assistant's answers go into the music stream. A Mini accepts the stream for
     * announcements (type 101) and reports it as playing, but nothing was heard, however it was signed. Calls (type 100),
     * signed with the whole header, and music do play.
     */
    val speaksWithMusic: Boolean get() = speaksWithMusic(sourceVersion)

    val hidDeviceCount: Int get() = hidDevices.size
    val supportsAudio: Boolean get() = audioFormats.isNotEmpty()

    /** Decodes a report from the device [uuid]; unknown devices yield nothing. */
    fun decodeHid(uuid: String, report: ByteArray): List<HidInputEvent> =
        hidDevices[uuid.lowercase()]?.let { HidReportParser.decodeReport(it, report) }.orEmpty()

    /** Picks the best stream & format for music/media playback, or null if unsupported. */
    fun selectMediaStream(): AudioStreamChoice? =
        pickOutput(CarPlayAudio.STREAM_MEDIA, listOf(CarPlayAudio.TYPE_MEDIA, CarPlayAudio.TYPE_DEFAULT, CarPlayAudio.TYPE_COMPATIBILITY), AudioFormatSpec.MEDIA_PREFERENCE)
            ?: pickOutput(CarPlayAudio.STREAM_MAIN, listOf(CarPlayAudio.TYPE_MEDIA, CarPlayAudio.TYPE_DEFAULT, CarPlayAudio.TYPE_COMPATIBILITY), AudioFormatSpec.MEDIA_PREFERENCE)

    /** Picks the best stream & format for navigation prompts and alerts, or null if unsupported. */
    fun selectPromptStream(): AudioStreamChoice? =
        pickOutput(CarPlayAudio.STREAM_ALT, listOf(CarPlayAudio.TYPE_DEFAULT, CarPlayAudio.TYPE_ALERT, CarPlayAudio.TYPE_COMPATIBILITY), AudioFormatSpec.VOICE_PREFERENCE)
            ?: pickOutput(CarPlayAudio.STREAM_MAIN, listOf(CarPlayAudio.TYPE_ALERT, CarPlayAudio.TYPE_DEFAULT, CarPlayAudio.TYPE_COMPATIBILITY), AudioFormatSpec.VOICE_PREFERENCE)

    /**
     * Picks the best type-100 format for [audioType] (e.g. "speechRecognition" or "telephony").
     * When the head unit offers microphone input on that entry, chooses a single format bit present
     * in both output and input masks so both directions share the same codec and sample rate.
     */
    fun selectVoiceStream(audioType: String): AudioStreamChoice? = voiceStreams(audioType).firstOrNull()

    /**
     * Every way to open that stream, best first, for cars that refuse one they listed: first those with
     * a microphone, or if there is none, those without.
     */
    fun voiceStreams(audioType: String): List<AudioStreamChoice> {
        val preference = if (audioType == CarPlayAudio.TYPE_SPEECH) AudioFormatSpec.SPEECH_PREFERENCE else AudioFormatSpec.VOICE_PREFERENCE
        for (candidate in listOf(audioType, CarPlayAudio.TYPE_DEFAULT, CarPlayAudio.TYPE_COMPATIBILITY)) {
            val entry = audioFormats.firstOrNull {
                it.type == CarPlayAudio.STREAM_MAIN && it.audioType.equals(candidate, ignoreCase = true)
            } ?: continue
            for (mask in listOf(entry.outputFormats and entry.inputFormats, entry.outputFormats)) {
                val formats = preference.filter { (mask and it.bit) != 0L }
                val withMic = mask != 0L && mask and entry.inputFormats == mask
                if (formats.isNotEmpty()) return formats.map { AudioStreamChoice(CarPlayAudio.STREAM_MAIN, audioType, it, supportsMic = withMic) }
            }
        }
        return emptyList()
    }

    /** How long the car says its sound takes, for the log. */
    fun describeLatencies(): String =
        audioLatencies.joinToString { "${it.type}/${it.audioType ?: "any"} out=${it.outputLatencyMicros / 1000} ms in=${it.inputLatencyMicros / 1000} ms" }.ifEmpty { "none" }

    /** What the car offers, for the log. */
    fun describeAudio(): String = audioFormats.joinToString { "${it.type}/${it.audioType} out=0x%x in=0x%x".format(it.outputFormats, it.inputFormats) }.ifEmpty { "none" }

    private fun pickOutput(streamType: Long, audioTypes: List<String>, preference: List<AudioFormatSpec>): AudioStreamChoice? {
        for (candidate in audioTypes) {
            val entry = audioFormats.firstOrNull {
                it.type == streamType && it.audioType.equals(candidate, ignoreCase = true)
            } ?: continue
            val fmt = preference.firstOrNull { (entry.outputFormats and it.bit) != 0L } ?: continue
            return AudioStreamChoice(streamType, entry.audioType, fmt, supportsMic = false)
        }
        return null
    }

    companion object {
        /** See the property of the same name. */
        internal fun speaksWithMusic(sourceVersion: String) = isOlder(sourceVersion)

        private fun isOlder(sourceVersion: String) = (sourceVersion.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE) < 500

        const val STREAM_MAIN_SCREEN = 110L

        /**
         * Parses identity/capability metadata from a pre-authentication GET /info response.
         * Real CarPlay head units (e.g. BMW/Mini EntryEVO) omit `displays`, `hidDevices`, and
         * `audioFormats` until after Pair-Verify encrypts the RTSP control channel.
         */
        fun parseIdentity(plist: PlistValue?): ReceiverIdentityInfo {
            val info = requireNotNull(plist as? PlistValue.PDict) { "/info is not a dictionary" }
            return ReceiverIdentityInfo(
                name = info.string("name") ?: "CarPlay receiver",
                deviceId = info.string("deviceID").orEmpty(),
                model = info.string("model").orEmpty(),
                sourceVersion = info.string("sourceVersion").orEmpty(),
                features = info.int("features") ?: 0L,
                statusFlags = info.int("statusFlags") ?: 0L
            )
        }

        /** Compact, safe diagnostic summary of a plist dictionary (keys, scalars, array counts). */
        fun summarize(plist: PlistValue?): String {
            val dict = plist as? PlistValue.PDict ?: return plist?.javaClass?.simpleName ?: "null"
            val parts = mutableListOf<String>()
            for ((key, value) in dict.entries) {
                val formatted = when (value) {
                    is PlistValue.PString -> "'${value.value.take(64)}'"
                    is PlistValue.PInt -> if (key == "features" || key == "statusFlags") {
                        "0x${java.lang.Long.toUnsignedString(value.value, 16)}"
                    } else value.value.toString()
                    is PlistValue.PBool -> value.value.toString()
                    is PlistValue.PReal -> value.value.toString()
                    is PlistValue.PData -> "<${value.bytes.size}B>"
                    is PlistValue.PArray -> if (key == "displays" || key == "streams") {
                        value.items.joinToString(prefix = "[", postfix = "]") { item ->
                            if (item is PlistValue.PDict) {
                                item.entries.entries.joinToString(prefix = "{", postfix = "}") { (dk, dv) ->
                                    val dvStr = when (dv) {
                                        is PlistValue.PString -> dv.value.take(36)
                                        is PlistValue.PInt -> dv.value.toString()
                                        is PlistValue.PBool -> dv.value.toString()
                                        is PlistValue.PReal -> dv.value.toString()
                                        is PlistValue.PData -> "<${dv.bytes.size}B>"
                                        is PlistValue.PArray -> "[${dv.items.size}]"
                                        is PlistValue.PDict -> "{${dv.entries.size}}"
                                        else -> dv.toString()
                                    }
                                    "$dk=$dvStr"
                                }
                            } else item.toString()
                        }
                    } else if (value.items.size <= 4 && value.items.all { it is PlistValue.PString }) {
                        value.items.joinToString(prefix = "[", postfix = "]") { "'${(it as PlistValue.PString).value}'" }
                    } else "[${value.items.size}]"
                    is PlistValue.PDict -> "{${value.entries.keys.joinToString(",")}}"
                    else -> value.toString()
                }
                parts += "$key=$formatted"
            }
            return parts.joinToString(" ")
        }

        /** Whether the car shows its night look now; null if it does not say. Cars write it in different ways. */
        fun nightMode(plist: PlistValue.PDict): Boolean? = when (val value = plist.entries["nightMode"]) {
            is PlistValue.PBool -> value.value
            is PlistValue.PInt -> value.value != 0L
            is PlistValue.PString -> when (value.value.lowercase()) { "1", "true" -> true; "0", "false" -> false; else -> null }
            else -> null
        }

        fun hasDisplay(plist: PlistValue?): Boolean {
            val dict = plist as? PlistValue.PDict ?: return false
            return dict.array("displays").orEmpty().any { it is PlistValue.PDict }
        }

        fun parse(plist: PlistValue?): ReceiverInfo = parseInternal(plist, fallbackDisplay = null)

        fun parseWithFallbackDisplay(plist: PlistValue?, fallbackDisplay: DisplayConfig): ReceiverInfo =
            parseInternal(plist, fallbackDisplay = fallbackDisplay)

        private fun parseInternal(plist: PlistValue?, fallbackDisplay: DisplayConfig?): ReceiverInfo {
            val info = requireNotNull(plist as? PlistValue.PDict) { "/info is not a dictionary" }
            val displays = info.array("displays").orEmpty().filterIsInstance<PlistValue.PDict>()
            val main = displays.firstOrNull { it.int("type") == STREAM_MAIN_SCREEN } ?: displays.firstOrNull()
            val resolvedDisplay = if (main != null) {
                displayConfig(main)
            } else {
                requireNotNull(fallbackDisplay) {
                    "Head unit reports no display (keys=${info.entries.keys.joinToString(",")})"
                }
            }

            val hid = LinkedHashMap<String, HidParsedDescriptor>()
            val rejected = mutableListOf<String>()
            for (device in info.array("hidDevices").orEmpty().filterIsInstance<PlistValue.PDict>()) {
                val uuid = device.string("uuid") ?: continue
                val descriptor = device.data("hidDescriptor") ?: continue
                try {
                    hid[uuid.lowercase()] = HidReportParser.parseDescriptor(descriptor)
                } catch (e: IllegalArgumentException) {
                    rejected += "${device.string("name") ?: uuid}: ${e.message}"
                }
            }
            val audioFormats = info.array("audioFormats").orEmpty().filterIsInstance<PlistValue.PDict>().mapNotNull { entry ->
                val type = entry.int("type") ?: return@mapNotNull null
                val audioType = entry.string("audioType") ?: CarPlayAudio.TYPE_DEFAULT
                val output = entry.int("audioOutputFormats") ?: 0L
                val input = entry.int("audioInputFormats") ?: 0L
                AudioFormatEntry(type, audioType, output, input)
            }
            val audioLatencies = info.array("audioLatencies").orEmpty().filterIsInstance<PlistValue.PDict>().mapNotNull { entry ->
                val type = entry.int("type") ?: return@mapNotNull null
                AudioLatencyEntry(
                    type = type,
                    audioType = entry.string("audioType"),
                    inputLatencyMicros = entry.int("inputLatencyMicros") ?: 0L,
                    outputLatencyMicros = entry.int("outputLatencyMicros") ?: 0L
                )
            }
            return ReceiverInfo(
                name = info.string("name") ?: "CarPlay receiver",
                deviceId = info.string("deviceID").orEmpty(),
                model = info.string("model").orEmpty(),
                sourceVersion = info.string("sourceVersion").orEmpty(),
                features = info.int("features") ?: 0L,
                mainDisplay = resolvedDisplay,
                hidDevices = hid,
                rejectedHidDevices = rejected,
                audioFormats = audioFormats,
                audioLatencies = audioLatencies,
                keepAliveSendStatsAsBody = info.bool("keepAliveSendStatsAsBody") ?: false,
                keepAliveLowPower = info.bool("keepAliveLowPower") ?: false,
                extendedFeatures = info.array("extendedFeatures").orEmpty().filterIsInstance<PlistValue.PString>().map { it.value }.toSet(),
                carLabel = info.string("oemIconLabel")?.takeIf { it.isNotBlank() },
                // Some cars send one picture, others a list of sizes.
                carIcon = info.array("oemIcons").orEmpty().filterIsInstance<PlistValue.PDict>()
                    .maxByOrNull { it.int("widthPixels") ?: 0L }?.data("imageData") ?: info.data("oemIcon"),
                stopsHiddenVideo = info.string("model") == "MTCA05" ||
                    info.string("manufacturer") == "Samuncle" && info.string("model") == "Angle"
            )
        }

        private fun displayConfig(display: PlistValue.PDict): DisplayConfig {
            fun dimension(key: String): Int {
                val value = display.int(key)
                require(value != null && value in 64..8192) { "Unusable display $key: $value" }
                return value.toInt()
            }
            fun millimetres(key: String) = display.int(key)?.takeIf { it in 1..5000 }?.toInt() ?: 0
            return DisplayConfig(
                uuid = display.string("uuid").orEmpty(),
                widthPixels = dimension("widthPixels"),
                heightPixels = dimension("heightPixels"),
                widthPhysicalMm = millimetres("widthPhysical"),
                heightPhysicalMm = millimetres("heightPhysical"),
                maxFps = (display.int("maxFPS") ?: 60L).coerceIn(1, 120).toInt()
            )
        }
    }
}
