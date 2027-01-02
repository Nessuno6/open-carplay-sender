package dev.carplaysender.app

import dev.carplaysender.protocol.session.ResourceTransfer
import kotlinx.coroutines.currentCoroutineContext
import dev.carplaysender.protocol.session.RtspStatusException
import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import dev.carplaysender.protocol.session.ActiveAudioStream
import dev.carplaysender.protocol.session.AudioFormatSpec
import dev.carplaysender.protocol.session.AudioStreamChoice
import dev.carplaysender.protocol.session.AudioStreamRequest
import dev.carplaysender.protocol.session.CarPlayAudio
import dev.carplaysender.protocol.session.ModeChangeRequest
import dev.carplaysender.protocol.session.Modes
import dev.carplaysender.protocol.session.SessionControl
import dev.carplaysender.launcher.CarCall
import dev.carplaysender.shizuku.ICarDisplayService
import dev.carplaysender.transport.AudioFrameDecoder
import dev.carplaysender.transport.AudioFrameEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Bridges Shizuku-captured phone audio (media, navigation prompts, VoIP calls) and car microphone
 * injection (for Gemini and VoIP) onto a running CarPlay session's UDP audio streams.
 */
class CarAudioController(
    private val context: Context,
    private val control: SessionControl,
    /** The app that records for the assistant, which gets the car's microphone. */
    private val assistantListener: () -> String?,
    /** False if the user wants assistants to keep the phone's microphone. */
    private val assistantHearsCar: () -> Boolean,
    /** False if notifications stay silent while the car is connected. */
    private val notificationSounds: () -> Boolean,
    /** Whether normal phone calls use the car too. */
    private val phoneCalls: () -> Boolean,
    private val log: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val stateMutex = Mutex()
    private val voiceMutex = Mutex()

    private var service: ICarDisplayService? = null
    private var captureJobs: List<Job> = emptyList()
    private var mediaSuppressed = AtomicBoolean(false)
    @Volatile private var screenEntity: Int = CarPlayAudio.ENTITY_CONTROLLER
    @Volatile private var screenPermanentEntity: Int = CarPlayAudio.ENTITY_CONTROLLER
    @Volatile private var audioEntity: Int = CarPlayAudio.ENTITY_ACCESSORY
    @Volatile private var audioPermanentEntity: Int = CarPlayAudio.ENTITY_ACCESSORY
    private val activeVoiceJob = AtomicReference<Job?>(null)
    private class VoiceChunk(val pcm: ByteArray, val audible: Boolean)
    private data class VoiceSink(val channel: Channel<VoiceChunk>, val sampleRate: Int, val channels: Int)

    private val activeVoiceChannel = AtomicReference<VoiceSink?>(null)
    @Volatile private var closed = false

    private val mediaChoice: AudioStreamChoice? = control.info.selectMediaStream()
    private val promptChoice: AudioStreamChoice? = control.info.selectPromptStream()
    private val speechChoices = control.info.voiceStreams(CarPlayAudio.TYPE_SPEECH)
    private val telephonyChoices = control.info.voiceStreams(CarPlayAudio.TYPE_TELEPHONY)
    private val mainChannel = MainAudioChannel()
    private val ducking = mediaChoice?.format?.let { MusicDucking(it.sampleRate, it.channels) }
    /** Announcements that go with the music, in cars that do not play them otherwise. */
    private val spoken = mediaChoice?.format
        ?.takeIf { control.info.speaksWithMusic && it.sampleRate == promptChoice?.format?.sampleRate && promptChoice.format.channels == 1 }
        ?.let { SpokenWithMusic(it.channels) }
    /** While the assistant has the car's sound. */
    @Volatile private var musicReturn: MusicReturn? = null

    init {
        if (!control.info.supportsAudio) {
            log("Head unit advertises no audio formats; sound stays on phone")
        } else {
            log(
                "Audio plan: media=${mediaChoice?.describe() ?: "none"}, " +
                    "prompts=${promptChoice?.describe() ?: "none"}, " +
                    "speech=${speechChoices.firstOrNull()?.describe() ?: "none"}" +
                    if (spoken != null) "; announcements and answers go with the music" else ""
            )
        }
    }

    /** Called whenever Shizuku connects, disconnects or restarts. */
    suspend fun setService(next: ICarDisplayService?) = stateMutex.withLock {
        if (closed || next === service) return
        stopAllCapturesLocked()
        service = next
        if (next == null || !control.info.supportsAudio) return

        val jobs = mutableListOf<Job>()
        mediaChoice?.let { choice ->
            jobs += scope.launch { runMediaLoop(next, choice) }
        }
        promptChoice?.let { choice ->
            jobs += scope.launch { runPromptLoop(next, choice) }
            jobs += scope.launch { readNotificationSounds(next, choice.format) }
        }
        if (telephonyChoices.firstOrNull()?.supportsMic == true) {
            jobs += scope.launch { monitorCalls(next) }
        }
        captureJobs = jobs
    }

    /** Opens bidirectional speechRecognition audio + car mic injection for the assistant. */
    fun startAssistantAudio() {
        scope.launch { prepareAssistantAudio() }
    }

    /**
     * Starts assistant audio and waits briefly for the mic injector and CarPlay speech stream
     * to be registered so the assistant sees the injected car microphone immediately on launch.
     */
    suspend fun prepareAssistantAudio() {
        val currentService = service ?: return
        if (closed || speechChoices.isEmpty()) return
        val ready = CompletableDeferred<Unit>()
        voiceMutex.withLock {
            activeVoiceJob.getAndSet(null)?.cancelAndJoin()
            val job = scope.launch {
                if (!mainChannel.speak { runAssistantSession(currentService, ready) }) {
                    log("A call has the car's sound and microphone, so the assistant uses the phone's")
                    ready.complete(Unit)
                }
            }
            activeVoiceJob.set(job)
        }
        withTimeoutOrNull(ASSISTANT_READY_MS) { ready.await() }
    }

    /** The user went back from the car's own screen to CarPlay. */
    fun onScreenWanted(openedApp: Boolean = false) {
        if (screenEntity == CarPlayAudio.ENTITY_CONTROLLER) {
            if (!openedApp) showScreenAgain() // a button for a certain app also works while CarPlay shows
            return
        }
        onChangeModes(ModeChangeRequest(listOf(ResourceTransfer(CarPlayAudio.RESOURCE_SCREEN, CarPlayAudio.TRANSFER_UNTAKE, 0))))
    }

    private val screenReturn = ScreenReturn()

    private fun showScreenAgain() {
        when (screenReturn.onWanted()) {
            ScreenReturn.Answer.NOTHING -> Unit
            ScreenReturn.Answer.TELL_AGAIN -> {
                log("CarPlay was asked for although it has the screen; telling the car again")
                scope.launch {
                    telling.withLock {
                        // Given away and taken back, because a car may ignore what it believes to know already.
                        for (owner in listOf(CarPlayAudio.ENTITY_ACCESSORY, CarPlayAudio.ENTITY_CONTROLLER)) {
                            // The car may have taken it meanwhile; what it is told about that comes next.
                            if (screenEntity == CarPlayAudio.ENTITY_CONTROLLER) runCatching { control.sendModesChanged(audioEntity, audioPermanentEntity, owner, owner) }
                        }
                    }
                }
            }
            ScreenReturn.Answer.NEW_STREAM -> {
                log("CarPlay was asked for again; starting the video over")
                control.renewScreen()
            }
        }
    }

    /** Returns who owns what now, which is the answer to the car; `modesChanged` follows. */
    fun onChangeModes(request: ModeChangeRequest): Modes {
        val screenTransfer = request.resources.firstOrNull { it.resourceId == CarPlayAudio.RESOURCE_SCREEN }
        val audioTransfer = request.resources.firstOrNull { it.resourceId == CarPlayAudio.RESOURCE_AUDIO }
        if (screenTransfer == null && audioTransfer == null) return modes()
        if (screenTransfer != null) {
            when (screenTransfer.transferType) {
                CarPlayAudio.TRANSFER_TAKE -> {
                    screenEntity = CarPlayAudio.ENTITY_ACCESSORY
                    screenPermanentEntity = CarPlayAudio.ENTITY_ACCESSORY
                    log("Car took screen ownership")
                }
                CarPlayAudio.TRANSFER_BORROW -> {
                    screenEntity = CarPlayAudio.ENTITY_ACCESSORY
                    log("Car borrowed screen ownership")
                }
                CarPlayAudio.TRANSFER_UNTAKE, CarPlayAudio.TRANSFER_UNBORROW -> {
                    screenEntity = CarPlayAudio.ENTITY_CONTROLLER
                    screenPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER
                    screenReturn.onReturned()
                    log("Car returned screen ownership")
                }
            }
        }
        if (audioTransfer != null) {
            when (audioTransfer.transferType) {
                CarPlayAudio.TRANSFER_TAKE -> {
                    mediaSuppressed.set(true)
                    audioEntity = CarPlayAudio.ENTITY_ACCESSORY
                    audioPermanentEntity = CarPlayAudio.ENTITY_ACCESSORY
                    log("Car took audio ownership; suspending media stream")
                }
                CarPlayAudio.TRANSFER_BORROW -> {
                    mediaSuppressed.set(true)
                    audioEntity = CarPlayAudio.ENTITY_ACCESSORY
                    log("Car borrowed audio ownership; suspending media stream")
                }
                CarPlayAudio.TRANSFER_UNTAKE, CarPlayAudio.TRANSFER_UNBORROW -> {
                    mediaSuppressed.set(false)
                    audioEntity = CarPlayAudio.ENTITY_CONTROLLER
                    audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER
                    log("Car returned audio ownership")
                }
            }
        }
        val modes = modes()
        scope.launch {
            runCatching { tellCar() }
            // Read anew, because another change may have overtaken this one.
            if (screenTransfer != null) control.setScreenVisible(screenEntity == CarPlayAudio.ENTITY_CONTROLLER)
        }
        return modes
    }

    private val telling = Mutex()

    /**
     * Tells the car who has its screen and sound. One message after the other, each with what is true when its
     * turn comes, so that the last one the car gets is right, however fast things changed.
     */
    private suspend fun tellCar(
        phoneHasSound: Boolean = false,
        speechMode: Int = CarPlayAudio.SPEECH_NONE,
        inCall: Boolean = false,
        /** The sound goes back to the car soon, as after an announcement. */
        briefly: Boolean = false
    ) = telling.withLock {
        control.sendModesChanged(
            audioEntity = if (phoneHasSound) CarPlayAudio.ENTITY_CONTROLLER else audioEntity,
            audioPermanentEntity = if (phoneHasSound && !briefly) CarPlayAudio.ENTITY_CONTROLLER else audioPermanentEntity,
            screenEntity = screenEntity,
            screenPermanentEntity = screenPermanentEntity,
            speechMode = speechMode,
            inCall = inCall
        )
    }

    private fun modes() = Modes(audioEntity, audioPermanentEntity, screenEntity, screenPermanentEntity)

    private suspend fun runMediaLoop(svc: ICarDisplayService, choice: AudioStreamChoice) {
        val fmt = choice.format
        val pfd = openCaptureSafely(svc, CHANNEL_MEDIA, fmt.sampleRate, fmt.channels) ?: return
        val chunkBytes = fmt.samplesPerPacket * fmt.channels * 2
        val buf = ByteArray(chunkBytes)
        var stream: ActiveAudioStream? = null
        var encoder: AudioFrameEncoder? = null
        var lastAudibleMs = 0L
        /** Chunks that piled up while the stream opened. They make all that follows late. */
        var behind = 0
        /** Whether the car knows that the phone plays music, rather than just announcing something. */
        var hasMusic = false

        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                while (scope.isActive && !closed) {
                    val read = readFully(input, buf)
                    if (read <= 0) break

                    if (mediaSuppressed.get() || mainChannel.taken) {
                        if (stream != null) {
                            encoder?.close(); encoder = null
                            closeStreamSafely(stream); stream = null
                            mainChannel.musicClosed()
                        }
                        if (mediaSuppressed.get()) {
                            hasMusic = false
                            spoken?.clear()
                        } else {
                            musicReturn?.heard(System.currentTimeMillis(), isAudible(buf, read))
                        }
                        continue
                    }

                    val now = System.currentTimeMillis()
                    val plays = isAudible(buf, read)
                    val audible = plays || spoken?.isWaiting(now) == true
                    if (audible) lastAudibleMs = now

                    if (plays && !hasMusic) {
                        hasMusic = true
                        if (stream != null) scope.launch { runCatching { tellCar(phoneHasSound = true) } }
                    }
                    if (stream == null) {
                        if (!audible) continue
                        val opened = mainChannel.openMusic {
                            runCatching {
                                tellCar(phoneHasSound = true, briefly = !hasMusic)
                            }
                            openStreamSafely(AudioStreamRequest(choice.type, choice.audioType, fmt, audioLatencyMs = MEDIA_LATENCY_MS))
                        } ?: continue
                        stream = opened
                        encoder = AudioFrameEncoder(fmt) { frame -> opened.downlink.submitFrame(frame) }
                        behind = input.available() / chunkBytes
                    } else if (!audible && behind > 0) {
                        behind-- // catches up where nobody hears it
                        continue
                    }

                    ducking?.apply(buf, read, now)
                    spoken?.mixInto(buf, read)
                    encoder?.encode(buf, 0, read)

                    if (!audible && now - lastAudibleMs >= MEDIA_IDLE_TEARDOWN_MS) {
                        encoder?.close(); encoder = null
                        stream?.let { closeStreamSafely(it) }
                        stream = null
                        mainChannel.musicClosed()
                        if (!hasMusic) scope.launch { runCatching { tellCar() } } // so that the radio goes on
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal shutdown.
        } catch (e: Exception) {
            log("Media audio loop stopped: ${e.message}")
        } finally {
            encoder?.close()
            stream?.let { closeStreamSafely(it) }
            mainChannel.musicClosed()
            runCatching { svc.closeAudioCapture(CHANNEL_MEDIA) }
        }
    }

    private val notifications = Channel<ByteArray>(25, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Takes the sounds of notifications away from the phone, and hands them to the other announcements only if wanted. */
    private suspend fun readNotificationSounds(svc: ICarDisplayService, format: AudioFormatSpec) {
        val pipe = openCaptureSafely(svc, CHANNEL_NOTIFICATIONS, format.sampleRate, format.channels) ?: return
        val buffer = ByteArray(format.samplesPerPacket * format.channels * 2)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                while (scope.isActive && !closed && readFully(input, buffer) == buffer.size) {
                    if (notificationSounds() && isAudible(buffer, buffer.size)) notifications.trySend(buffer.copyOf())
                }
            }
        } catch (e: IOException) {
            log("Notification sounds stopped: ${e.message}")
        } finally {
            runCatching { svc.closeAudioCapture(CHANNEL_NOTIFICATIONS) }
        }
    }

    private suspend fun runPromptLoop(svc: ICarDisplayService, choice: AudioStreamChoice) {
        var lastAnnouncedMs = 0L
        val fmt = choice.format
        val pfd = openCaptureSafely(svc, CHANNEL_PROMPTS, fmt.sampleRate, fmt.channels) ?: return
        val chunkBytes = fmt.samplesPerPacket * fmt.channels * 2
        val buf = ByteArray(chunkBytes)
        var stream: ActiveAudioStream? = null
        var encoder: AudioFrameEncoder? = null
        var lastAudibleMs = 0L

        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                while (scope.isActive && !closed) {
                    val read = readFully(input, buf)
                    if (read <= 0) break

                    // While the assistant speech stream (type 100) is active with a matching PCM format,
                    // forward EVERY 20 ms chunk continuously so the assistant stream stays locked 1:1
                    // to AudioRecord's hardware clock with no dropped quiet syllables or drift.
                    val voiceSink = activeVoiceChannel.get()
                    val notification = notifications.tryReceive().getOrNull()
                    // Not while the assistant listens, which would take it for its own voice.
                    if (notification != null && voiceSink == null) Pcm.mix(buf, notification).copyInto(buf)
                    if (voiceSink != null && voiceSink.sampleRate == fmt.sampleRate && voiceSink.channels == fmt.channels) {
                        if (stream != null) {
                            encoder?.close(); encoder = null
                            closeStreamSafely(stream); stream = null
                        }
                        voiceSink.channel.trySend(VoiceChunk(buf.copyOf(read), isAudible(buf, read)))
                        continue
                    }

                    val now = System.currentTimeMillis()
                    val audible = isAudible(buf, read)
                    if (audible) lastAudibleMs = now
                    ducking?.onPrompt(now, audible)
                    if (spoken != null) {
                        if (audible) {
                            if (now - lastAnnouncedMs > ANNOUNCEMENT_GAP_MS) log("Something is said, together with the music")
                            lastAnnouncedMs = now
                        }
                        if (audible || now - lastAudibleMs < PROMPT_TAIL_MS) spoken.add(buf, read, now)
                        continue
                    }

                    if (stream == null) {
                        if (!audible) continue
                        val opened = openStreamSafely(
                            AudioStreamRequest(choice.type, choice.audioType, fmt, audioLatencyMs = PROMPT_LATENCY_MS)
                        ) ?: continue
                        stream = opened
                        encoder = AudioFrameEncoder(fmt) { frame -> opened.downlink.submitFrame(frame) }
                    }

                    encoder?.encode(buf, 0, read)

                    // Keep feeding trailing silence briefly so the receiver finishes playing the
                    // prompt before TEARDOWN flushes its track buffer.
                    if (!audible && now - lastAudibleMs >= PROMPT_TAIL_MS) {
                        encoder?.close(); encoder = null
                        stream?.let { closeStreamSafely(it) }
                        stream = null
                    }
                }
            }
        } catch (_: CancellationException) {
            // Normal shutdown.
        } catch (e: Exception) {
            log("Prompt audio loop stopped: ${e.message}")
        } finally {
            encoder?.close()
            stream?.let { closeStreamSafely(it) }
            runCatching { svc.closeAudioCapture(CHANNEL_PROMPTS) }
        }
    }

    /** An open type-100 stream with the car's microphone behind it, if the car has one to give. */
    private inner class VoiceLink(private val svc: ICarDisplayService, private val micUid: Int?) {
        lateinit var format: AudioFormatSpec
        lateinit var stream: ActiveAudioStream
        /** The car was asked for its microphone. */
        val hasMic get() = decoder != null
        @Volatile var micFrames = 0
            private set
        val unusablePackets get() = if (::stream.isInitialized) stream.uplink?.invalidPackets ?: 0 else 0
        @Volatile private var micOut: ParcelFileDescriptor.AutoCloseOutputStream? = null
        private var decoder: AudioFrameDecoder? = null
        private var level: SoundLevel? = null
        @Volatile private var firstByte = -1

        /** What the car's microphone heard, for the log. */
        fun describeMic() = (level?.describe() ?: "no sound") + if (firstByte >= 0) ", packets begin with 0x%02X".format(firstByte) else ""

        /**
         * Closes the music first, which shares the car's main channel, and then asks for one format after
         * the other, because cars refuse some that they list. False if the car takes none.
         */
        suspend fun open(choices: List<AudioStreamChoice>): Boolean {
            if (!mainChannel.take()) log("The music stream did not close in time")
            val vocoder = if (VOCODER_INFO in control.info.extendedFeatures) listOf(null, VOCODER_RATE) else listOf(null)
            for (rate in vocoder) for (choice in choices) {
                val mic = if (choice.supportsMic && micUid != null) prepareMic(choice.format) else null
                if (mic == null) { // or the one of a format that was refused would seem to be in use
                    decoder?.close()
                    decoder = null
                }
                val request = AudioStreamRequest(
                    choice.type, choice.audioType, choice.format, VOICE_LATENCY_MS, wantMicrophone = mic != null, vocoderRate = rate
                )
                val opened = try {
                    control.openAudioStream(request, mic?.let { decoder -> { packet ->
                        micFrames++
                        packet.payload.firstOrNull()?.let { firstByte = it.toInt() and 0xFF }
                        decoder.decode(packet.payload)
                    } })
                } catch (e: RtspStatusException) {
                    log("The car refused ${choice.describe()}${if (rate != null) " with vocoder" else ""}: ${e.message}")
                    null
                } catch (e: IOException) {
                    log("Could not open audio stream type=${choice.type}: ${e.message}")
                    return false
                } ?: continue
                format = choice.format
                stream = opened
                return true
            }
            return false
        }

        private fun prepareMic(format: AudioFormatSpec): AudioFrameDecoder? = try {
            decoder?.close()
            AudioFrameDecoder(format) { pcm ->
                level?.add(pcm)
                runCatching { micOut?.write(pcm) }
            }.also {
                decoder = it
                level = SoundLevel(it.outputSampleRate)
            }
        } catch (e: Exception) {
            log("Could not read the car's microphone: ${e.message}")
            decoder = null
            null
        }

        /**
         * Gives the app the car's microphone instead of the phone's. Only once the car's sound arrives: taking
         * it away again right before an assistant starts seems to keep that from listening.
         */
        fun useCarMic() {
            val rate = decoder?.outputSampleRate ?: return
            micOut = try {
                svc.openMicInjection(micUid!!, rate, 1)?.let { ParcelFileDescriptor.AutoCloseOutputStream(it) }
            } catch (e: Exception) {
                log("Could not open car mic injection: ${e.message}")
                null
            }
        }

        suspend fun close() {
            if (::stream.isInitialized) closeStreamSafely(stream)
            runCatching { micOut?.close() }
            decoder?.close()
            runCatching { svc.closeMicInjection() }
            mainChannel.release() // the music may open its stream again
        }
    }

    private suspend fun runAssistantSession(svc: ICarDisplayService, ready: CompletableDeferred<Unit>) {
        val link = VoiceLink(svc, resolveAssistantUid())
        var encoder: AudioFrameEncoder? = null
        var others: Job? = null
        val promptForward = Channel<VoiceChunk>(16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val otherSound = Channel<ByteArray>(8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        // Sound is captured as the prompts are, and slowed down here if the car wants speech at a lower rate.
        val captureRate = promptChoice?.format?.sampleRate ?: speechChoices.first().format.sampleRate
        val voiceSink = VoiceSink(promptForward, captureRate, 1)
        activeVoiceChannel.set(voiceSink)
        var hasSpoken = false

        try {
            if (!link.open(speechChoices)) return
            val fmt = link.format
            val stream = link.stream
            val factor = captureRate / fmt.sampleRate
            if (factor < 1 || captureRate % fmt.sampleRate != 0) {
                log("Cannot turn $captureRate Hz into ${fmt.sampleRate} Hz; replies go with the prompts")
                activeVoiceChannel.compareAndSet(voiceSink, null)
            } else {
                others = scope.launch { readOtherAssistantSound(svc, captureRate, otherSound) }
            }
            encoder = AudioFrameEncoder(fmt) { frame -> stream.downlink.submitFrame(frame) }
            runCatching {
                tellCar(phoneHasSound = true, speechMode = CarPlayAudio.SPEECH_RECOGNIZING)
            }
            log("Assistant audio active (mic=${link.hasMic}, ${fmt.codec}@${fmt.sampleRate}Hz, internet: ${describeInternet()})")
            val keepAlive = AudioFrameEncoder.quietKeepAlivePcm(fmt)
            val openedMs = System.currentTimeMillis()
            var startMs = openedMs
            var turn = AssistantTurn(openedMs)
            val music = MusicReturn(openedMs).also { musicReturn = it }
            val listener = assistantListener()
            val carMic = assistantHearsCar()
            var lastSpokenMs = 0L
            var audibleRunFrames = 0
            /** The latest sound, so that an answer that moves over to the music keeps its beginning. */
            val recent = ArrayDeque<VoiceChunk>()
            val paceMs = fmt.frameDurationMs.toLong().coerceAtLeast(10L)

            // Discard any stale chunks buffered during RTSP SETUP so we don't burst into the
            // receiver's jitter buffer, then seed one quiet frame to trigger mic recording immediately.
            while (promptForward.tryReceive().isSuccess) Unit
            encoder.encode(keepAlive, 0, keepAlive.size)

            while (scope.isActive && !closed) {
                // Paced directly by AudioRecord's hardware clock via promptForward; fall back to
                // keep-alive only if capture pauses longer than ~1.5 frame intervals.
                val prompt = withTimeoutOrNull(paceMs + 15L) { promptForward.receive() }
                val other = otherSound.tryReceive().getOrNull()
                val sound = when {
                    other == null -> prompt
                    prompt == null -> VoiceChunk(other, audible = true)
                    else -> VoiceChunk(Pcm.mix(prompt.pcm, other), audible = true)
                }
                val chunk = sound?.let { VoiceChunk(Pcm.slowDown(it.pcm, factor), it.audible) }
                if (spoken != null && sound != null) {
                    recent.addLast(sound)
                    if (recent.size > RECENT_CHUNKS) recent.removeFirst()
                }
                val now = System.currentTimeMillis()
                // The assistant waits for this, so that it hears one microphone from its first word on.
                if (!ready.isCompleted && (link.micFrames > 0 || !link.hasMic || !carMic || now - openedMs >= CAR_MIC_WAIT_MS)) {
                    if (!carMic) log("The assistant keeps the phone's microphone, as set")
                    else if (link.micFrames > 0) link.useCarMic()
                    else if (link.hasMic) log("No usable sound from the car's microphone; using the phone's")
                    startMs = now
                    turn = AssistantTurn(now)
                    ready.complete(Unit)
                }
                if (chunk != null) {
                    if (chunk.audible) {
                        audibleRunFrames++
                        // Ignore Gemini's short (<350 ms) start-listening chime so we don't
                        // switch to SPEECH_SPEAKING and tear down the mic while the user is talking.
                        val pastChimeWindow = now - startMs >= ASSISTANT_CHIME_IGNORE_MS
                        // Not while it listens, because the car's microphone goes with this stream.
                        if (spoken != null && audibleRunFrames % 9 == 0 && audibleRunFrames >= 18 && pastChimeWindow &&
                            (listener == null || !runCatching { svc.isListening(listener) }.getOrDefault(false))
                        ) {
                            hasSpoken = true
                            log("The assistant answers, together with the music")
                            recent.dropWhile { !it.audible }.forEach { spoken.add(it.pcm, it.pcm.size, now) }
                            activeVoiceChannel.compareAndSet(voiceSink, null)
                            while (true) promptForward.tryReceive().getOrNull()?.let { spoken.add(it.pcm, it.pcm.size, now) } ?: break
                            break
                        }
                        if (!hasSpoken && (audibleRunFrames >= 18 && pastChimeWindow || audibleRunFrames >= 25)) {
                            hasSpoken = true
                            // Never block the 20 ms audio loop on an RTSP control round-trip.
                            scope.launch {
                                runCatching {
                                    tellCar(phoneHasSound = true, speechMode = CarPlayAudio.SPEECH_SPEAKING)
                                }
                            }
                        }
                        if (hasSpoken) {
                            lastSpokenMs = now
                            turn.heard(now)
                        }
                        encoder.encode(chunk.pcm, 0, chunk.pcm.size)
                    } else {
                        audibleRunFrames = 0
                        if (hasSpoken && now - lastSpokenMs < SPEECH_PAUSE_HOLD_MS) {
                            // Keep feeding real captured PCM across brief pauses between words so
                            // speech tails never get clipped or spliced against synthetic tone.
                            encoder.encode(chunk.pcm, 0, chunk.pcm.size)
                        } else {
                            encoder.encode(keepAlive, 0, keepAlive.size)
                        }
                    }
                } else {
                    audibleRunFrames = 0
                    encoder.encode(keepAlive, 0, keepAlive.size)
                }

                val musicIsBack = music.isBack(now)
                if (turn.isOver(now, musicIsBack) { listener != null && runCatching { svc.isListening(listener) }.getOrDefault(false) }) {
                    if (musicIsBack) log("The music goes on, so the assistant is done")
                    break
                }
            }
        } catch (_: CancellationException) {
            // Cancelled by a newer assistant press or session shutdown.
        } catch (e: Exception) {
            log("Assistant audio ended: ${e.message}")
        } finally {
            ready.complete(Unit)
            musicReturn = null
            activeVoiceChannel.compareAndSet(voiceSink, null)
            promptForward.close()
            others?.cancel()
            runCatching { svc.closeAudioCapture(CHANNEL_ASSISTANT) }
            encoder?.close()
            withContext(NonCancellable) { link.close() }
            runCatching {
                withContext(NonCancellable) {
                    tellCar(phoneHasSound = true, speechMode = CarPlayAudio.SPEECH_NONE)
                }
            }
            log("Assistant audio ended (reply heard=$hasSpoken, microphone packets=${link.micFrames}, unusable=${link.unusablePackets})")
            if (link.hasMic) log("The car's microphone heard: ${link.describeMic()}")
        }
    }

    /** What the assistant plays in a way the other captures do not cover, for instance marked as a call. */
    private suspend fun readOtherAssistantSound(svc: ICarDisplayService, sampleRate: Int, to: Channel<ByteArray>) {
        val pipe = openCaptureSafely(svc, CHANNEL_ASSISTANT, sampleRate, 1) ?: return
        val buffer = ByteArray(sampleRate / 50 * 2)
        var heard = false
        runCatching {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                while (currentCoroutineContext().isActive && readFully(input, buffer) == buffer.size) {
                    if (!isAudible(buffer, buffer.size)) continue
                    if (!heard) log("The assistant plays outside the usual channels")
                    heard = true
                    to.trySend(buffer.copyOf())
                }
            }
        }
    }

    /**
     * Routes confirmed VoIP calls (MODE_IN_COMMUNICATION settled after 700 ms, catching Wi-Fi
     * calling too) over CarPlay type-100 telephony. Mobile calls (MODE_IN_CALL) go there only if the user wants
     * it and they are not on a headset or the car's Bluetooth, so that a call is never left silent.
     */
    private suspend fun monitorCalls(svc: ICarDisplayService) {
        var refused = false
        while (scope.isActive && !closed) {
            if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION && activeVoiceChannel.get() == null) {
                delay(CALL_MODE_SETTLE_MS)
                if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION && activeVoiceChannel.get() == null) {
                    mainChannel.speak { runCallSession(svc, mobile = false) }
                }
            }
            if (audioManager.mode != AudioManager.MODE_IN_CALL) refused = false
            if (!refused && mobileCallGoesToCar() && activeVoiceChannel.get() == null) {
                delay(CALL_MODE_SETTLE_MS) // one over Wi-Fi changes its mode at once
                if (mobileCallGoesToCar() && activeVoiceChannel.get() == null) {
                    if (!runCatching { svc.canCarryCall() }.getOrDefault(false)) refused = true
                    else mainChannel.speak { refused = !runCallSession(svc, mobile = true) }
                }
            }
            delay(CALL_POLL_MS)
        }
    }

    private fun mobileCallGoesToCar() = PhoneCalls.goesToCar(audioManager.mode, audioManager.communicationDevice?.type, phoneCalls())

    private val tone = Channel<ByteArray>(8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * While it rings at the other end, Android plays the tone for that itself, like the sound of an internet call. This
     * takes it away from the phone and hands it on for the car. Ends when it is cancelled, as the other person answers.
     */
    private suspend fun readRingingTone(svc: ICarDisplayService, format: AudioFormatSpec) {
        val pipe = openCaptureSafely(svc, CHANNEL_VOIP_DOWNLINK, format.sampleRate, format.channels) ?: return
        val buffer = ByteArray(format.samplesPerPacket * format.channels * 2)
        var heard = false
        while (tone.tryReceive().isSuccess) Unit // of the call before
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                while (currentCoroutineContext().isActive && readFully(input, buffer) == buffer.size) {
                    if (!heard && isAudible(buffer, buffer.size)) {
                        heard = true
                        log("The ringing tone goes to the car")
                    }
                    tone.trySend(buffer.copyOf())
                }
            }
        } catch (e: IOException) {
            log("The ringing tone stopped: ${e.message}")
        } finally {
            runCatching { svc.closeAudioCapture(CHANNEL_VOIP_DOWNLINK) }
        }
    }

    /** False if the call could not be brought to the car. */
    private suspend fun runCallSession(svc: ICarDisplayService, mobile: Boolean): Boolean {
        val name = if (mobile) "Phone call" else "VoIP call"
        val downlink = if (mobile) CHANNEL_CALL else CHANNEL_VOIP_DOWNLINK
        fun goesOn() = if (mobile) mobileCallGoesToCar() else audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        val link = VoiceLink(svc, if (mobile) UID_PHONE_CALL else UID_PRESET_VOICE_COMMUNICATION)
        var active = false
        var heard: SoundLevel? = null
        var encoder: AudioFrameEncoder? = null

        try {
            if (!link.open(telephonyChoices) || !link.hasMic) return false
            val fmt = link.format
            val stream = link.stream
            val downlinkPfd = openCaptureSafely(svc, downlink, fmt.sampleRate, fmt.channels) ?: return false
            active = true
            encoder = AudioFrameEncoder(fmt) { frame -> stream.downlink.submitFrame(frame) }
            runCatching {
                tellCar(phoneHasSound = true, inCall = true)
            }
            log("$name audio active (${fmt.codec}@${fmt.sampleRate}Hz)")
            var carMic = false
            val caller = SoundLevel(fmt.sampleRate).also { heard = it }
            val ringingTone = if (mobile && CarPhone.call.value?.state == CarCall.State.DIALING) scope.launch { readRingingTone(svc, fmt) } else null
            val silence = PhoneSilence { silent ->
                log(if (silent) "The phone itself is quiet during the call" else "Nothing came from the call, so the phone may sound again")
                runCatching { svc.setPhoneSilent(silent) }
            }

            val buf = ByteArray(fmt.samplesPerPacket * fmt.channels * 2)
            ParcelFileDescriptor.AutoCloseInputStream(downlinkPfd).use { input ->
                while (scope.isActive && !closed && goesOn()) {
                    val read = readFully(input, buf)
                    if (read <= 0) break
                    if (!carMic && link.micFrames > 0) {
                        carMic = true
                        link.useCarMic()
                    }
                    if (mobile) {
                        val ringing = when (CarPhone.call.value?.state) {
                            null -> null
                            CarCall.State.DIALING -> true
                            else -> false
                        }
                        silence.onSound(buf.any { it != 0.toByte() }, ringing, System.currentTimeMillis())
                        if (ringing == true) tone.tryReceive().getOrNull()?.let { if (!isAudible(buf, read)) it.copyInto(buf) }
                        else ringingTone?.cancel()
                    }
                    caller.add(buf.copyOf(read))
                    encoder.encode(buf, 0, read)
                }
            }
        } catch (_: CancellationException) {
            // Normal shutdown.
        } catch (e: Exception) {
            log("$name audio stopped: ${e.message}")
        } finally {
            encoder?.close()
            withContext(NonCancellable) { link.close() }
            runCatching { svc.closeAudioCapture(downlink) }
            if (mobile) runCatching { svc.closeAudioCapture(CHANNEL_VOIP_DOWNLINK) }
            runCatching {
                withContext(NonCancellable) {
                    tellCar(phoneHasSound = true, inCall = false)
                }
            }
            log("$name audio ended (microphone packets=${link.micFrames}, unusable=${link.unusablePackets})")
            if (link.hasMic) log("The car's microphone heard: ${link.describeMic()}")
            heard?.let { log("The other person was heard: ${it.describe()}") }
        }
        return active
    }

    private suspend fun openCaptureSafely(
        svc: ICarDisplayService,
        channel: Int,
        sampleRate: Int,
        channels: Int
    ): ParcelFileDescriptor? = try {
        svc.openAudioCapture(channel, sampleRate, channels)
    } catch (e: Exception) {
        log("Audio capture ch=$channel unavailable: ${e.message}")
        null
    }

    private suspend fun openStreamSafely(
        request: AudioStreamRequest,
        onMicFrame: ((dev.carplaysender.protocol.session.OpenedAudioPacket) -> Unit)? = null
    ): ActiveAudioStream? = try {
        control.openAudioStream(request, onMicFrame)
    } catch (e: IOException) {
        log("Could not open audio stream type=${request.type}: ${e.message}")
        null
    }

    private suspend fun closeStreamSafely(stream: ActiveAudioStream) {
        withContext(NonCancellable) {
            runCatching { control.closeAudioStream(stream) }
        }
    }

    /** What other apps reach the internet through. Assistants stay silent without it, and a car's Wi-Fi often has none. */
    private fun describeInternet(): String = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return@runCatching "none"
        val way = when {
            network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            else -> "other"
        }
        way + if (network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) ", works" else ", not confirmed"
    }.getOrDefault("unknown")

    private fun resolveAssistantUid(): Int? {
        val pkg = assistantListener() ?: return null
        return runCatching { context.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull()
    }

    private suspend fun stopAllCapturesLocked() {
        activeVoiceJob.getAndSet(null)?.cancelAndJoin()
        withContext(NonCancellable) {
            val svc = service
            stopReading(captureJobs) {
                for (channel in listOf(CHANNEL_MEDIA, CHANNEL_PROMPTS, CHANNEL_VOIP_DOWNLINK, CHANNEL_ASSISTANT, CHANNEL_NOTIFICATIONS, CHANNEL_CALL)) {
                    runCatching { svc?.closeAudioCapture(channel) }
                }
            }
            captureJobs = emptyList()
            runCatching { svc?.closeMicInjection() }
        }
    }

    suspend fun close() = withContext(NonCancellable) {
        closed = true
        stateMutex.withLock {
            stopAllCapturesLocked()
            service = null
        }
        scope.coroutineContext.job.cancelAndJoin()
    }

    private fun AudioStreamChoice.describe() =
        "type=$type/${format.codec}@${format.sampleRate}Hz" + if (supportsMic) "+mic" else ""

    private companion object {
        const val CHANNEL_MEDIA = 0
        const val CHANNEL_PROMPTS = 1
        const val CHANNEL_VOIP_DOWNLINK = 2
        const val CHANNEL_ASSISTANT = 3
        const val CHANNEL_NOTIFICATIONS = 4
        const val CHANNEL_CALL = 5
        const val UID_PHONE_CALL = -2
        const val UID_PRESET_VOICE_COMMUNICATION = -1

        const val VOCODER_INFO = "vocoderInfo"
        const val VOCODER_RATE = 16_000

        /** How much music the car keeps in reserve. It asked for a second before, and all sound was that late. */
        const val MEDIA_LATENCY_MS = 250
        const val PROMPT_LATENCY_MS = 120
        const val VOICE_LATENCY_MS = 240
        const val MEDIA_IDLE_TEARDOWN_MS = 2_500L
        const val PROMPT_TAIL_MS = 600L
        const val ANNOUNCEMENT_GAP_MS = 3_000L
        /** Cars start recording up to half a second after the stream opens. */
        const val CAR_MIC_WAIT_MS = 1_000L
        const val ASSISTANT_READY_MS = 4_000L
        const val ASSISTANT_CHIME_IGNORE_MS = 1_200L
        const val SPEECH_PAUSE_HOLD_MS = 600L
        /** Of 20 ms each. */
        const val RECENT_CHUNKS = 50
        const val CALL_MODE_SETTLE_MS = 700L
        const val CALL_POLL_MS = 500L
        const val SILENCE_PEAK_THRESHOLD = 16

        fun readFully(input: java.io.InputStream, buf: ByteArray): Int {
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) return if (off == 0) -1 else off
                off += n
            }
            return off
        }

        fun isAudible(pcmLe: ByteArray, length: Int): Boolean {
            var i = 0
            while (i + 1 < length) {
                val sample = (pcmLe[i].toInt() and 0xFF) or (pcmLe[i + 1].toInt() shl 8)
                if (abs(sample) >= SILENCE_PEAK_THRESHOLD) return true
                i += 2
            }
            return false
        }
    }
}
