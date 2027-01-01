package dev.carplaysender.app

import android.content.Context
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import dev.carplaysender.protocol.session.ActiveAudioStream
import dev.carplaysender.protocol.session.AudioFormatSpec
import dev.carplaysender.protocol.session.AudioStreamChoice
import dev.carplaysender.protocol.session.AudioStreamRequest
import dev.carplaysender.protocol.session.CarPlayAudio
import dev.carplaysender.protocol.session.ModeChangeRequest
import dev.carplaysender.protocol.session.SessionControl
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
    private val speechChoice: AudioStreamChoice? = control.info.selectVoiceStream(CarPlayAudio.TYPE_SPEECH)
    private val telephonyChoice: AudioStreamChoice? = control.info.selectVoiceStream(CarPlayAudio.TYPE_TELEPHONY)

    init {
        if (!control.info.supportsAudio) {
            log("Head unit advertises no audio formats; sound stays on phone")
        } else {
            log(
                "Audio plan: media=${mediaChoice?.describe() ?: "none"}, " +
                    "prompts=${promptChoice?.describe() ?: "none"}, " +
                    "speech=${speechChoice?.describe() ?: "none"}"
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
        }
        if (telephonyChoice?.supportsMic == true) {
            jobs += scope.launch { monitorVoipCalls(next, telephonyChoice) }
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
        val choice = speechChoice ?: return
        if (closed) return
        val ready = CompletableDeferred<Unit>()
        voiceMutex.withLock {
            activeVoiceJob.getAndSet(null)?.cancelAndJoin()
            val job = scope.launch { runAssistantSession(currentService, choice, ready) }
            activeVoiceJob.set(job)
        }
        withTimeoutOrNull(1_500L) { ready.await() }
    }

    fun onChangeModes(request: ModeChangeRequest) {
        val screenTransfer = request.resources.firstOrNull { it.resourceId == CarPlayAudio.RESOURCE_SCREEN }
        val audioTransfer = request.resources.firstOrNull { it.resourceId == CarPlayAudio.RESOURCE_AUDIO }
        if (screenTransfer == null && audioTransfer == null) return
        scope.launch {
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
            runCatching {
                control.sendModesChanged(
                    audioEntity = audioEntity,
                    audioPermanentEntity = audioPermanentEntity,
                    screenEntity = screenEntity,
                    screenPermanentEntity = screenPermanentEntity
                )
            }
        }
    }

    private suspend fun runMediaLoop(svc: ICarDisplayService, choice: AudioStreamChoice) {
        val fmt = choice.format
        val pfd = openCaptureSafely(svc, CHANNEL_MEDIA, fmt.sampleRate, fmt.channels) ?: return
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

                    if (mediaSuppressed.get()) {
                        if (stream != null) {
                            encoder?.close(); encoder = null
                            closeStreamSafely(stream); stream = null
                        }
                        continue
                    }

                    val now = System.currentTimeMillis()
                    val audible = isAudible(buf, read)
                    if (audible) lastAudibleMs = now

                    if (stream == null) {
                        if (!audible) continue
                        runCatching {
                            control.sendModesChanged(
                                audioEntity = CarPlayAudio.ENTITY_CONTROLLER,
                                audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER
                            )
                        }
                        val opened = openStreamSafely(
                            AudioStreamRequest(choice.type, choice.audioType, fmt, audioLatencyMs = MEDIA_LATENCY_MS)
                        ) ?: continue
                        stream = opened
                        encoder = AudioFrameEncoder(fmt) { frame -> opened.downlink.submitFrame(frame) }
                    }

                    encoder?.encode(buf, 0, read)

                    if (!audible && now - lastAudibleMs >= MEDIA_IDLE_TEARDOWN_MS) {
                        encoder?.close(); encoder = null
                        stream?.let { closeStreamSafely(it) }
                        stream = null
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
            runCatching { svc.closeAudioCapture(CHANNEL_MEDIA) }
        }
    }

    private suspend fun runPromptLoop(svc: ICarDisplayService, choice: AudioStreamChoice) {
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

                    if (stream == null) {
                        if (!audible) continue
                        val opened = openStreamSafely(
                            AudioStreamRequest(choice.type, choice.audioType, fmt, audioLatencyMs = VOICE_LATENCY_MS)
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

    private suspend fun runAssistantSession(
        svc: ICarDisplayService,
        choice: AudioStreamChoice,
        ready: CompletableDeferred<Unit>
    ) {
        val fmt = choice.format
        val assistantUid = resolveAssistantUid()
        var micPipe: ParcelFileDescriptor? = null
        var micOut: ParcelFileDescriptor.AutoCloseOutputStream? = null
        var decoder: AudioFrameDecoder? = null
        var stream: ActiveAudioStream? = null
        var encoder: AudioFrameEncoder? = null
        val promptForward = Channel<VoiceChunk>(16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val voiceSink = VoiceSink(promptForward, fmt.sampleRate, fmt.channels)
        activeVoiceChannel.set(voiceSink)

        try {
            val wantMic = choice.supportsMic && assistantUid != null
            if (wantMic) {
                decoder = AudioFrameDecoder(fmt) { pcm ->
                    runCatching { micOut?.write(pcm) }
                }
                micPipe = try {
                    svc.openMicInjection(assistantUid!!, decoder.outputSampleRate, 1)
                } catch (e: Exception) {
                    log("Could not open car mic injection: ${e.message}")
                    null
                }
                if (micPipe != null) {
                    micOut = ParcelFileDescriptor.AutoCloseOutputStream(micPipe)
                }
            }

            val opened = openStreamSafely(
                request = AudioStreamRequest(
                    type = choice.type,
                    audioType = choice.audioType,
                    format = fmt,
                    audioLatencyMs = VOICE_LATENCY_MS,
                    wantMicrophone = micOut != null
                ),
                onMicFrame = if (micOut != null && decoder != null) { packet ->
                    decoder.decode(packet.payload)
                } else null
            ) ?: return
            stream = opened
            encoder = AudioFrameEncoder(fmt) { frame -> opened.downlink.submitFrame(frame) }
            runCatching {
                control.sendModesChanged(
                    audioEntity = CarPlayAudio.ENTITY_CONTROLLER,
                    audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER,
                    speechMode = CarPlayAudio.SPEECH_RECOGNIZING
                )
            }
            log("Assistant audio active (mic=${micOut != null}, ${fmt.codec}@${fmt.sampleRate}Hz)")
            ready.complete(Unit)

            val keepAlive = AudioFrameEncoder.quietKeepAlivePcm(fmt)
            val startMs = System.currentTimeMillis()
            var lastSpokenMs = 0L
            var hasSpoken = false
            var audibleRunFrames = 0
            val paceMs = fmt.frameDurationMs.toLong().coerceAtLeast(10L)

            // Discard any stale chunks buffered during RTSP SETUP so we don't burst into the
            // receiver's jitter buffer, then seed one quiet frame to trigger mic recording immediately.
            while (promptForward.tryReceive().isSuccess) Unit
            encoder.encode(keepAlive, 0, keepAlive.size)

            while (scope.isActive && !closed) {
                // Paced directly by AudioRecord's hardware clock via promptForward; fall back to
                // keep-alive only if capture pauses longer than ~1.5 frame intervals.
                val chunk = withTimeoutOrNull(paceMs + 15L) { promptForward.receive() }
                val now = System.currentTimeMillis()
                if (chunk != null) {
                    if (chunk.audible) {
                        audibleRunFrames++
                        // Ignore Gemini's short (<350 ms) start-listening chime so we don't
                        // switch to SPEECH_SPEAKING and tear down the mic while the user is talking.
                        val pastChimeWindow = now - startMs >= ASSISTANT_CHIME_IGNORE_MS
                        if (!hasSpoken && (audibleRunFrames >= 18 && pastChimeWindow || audibleRunFrames >= 25)) {
                            hasSpoken = true
                            // Never block the 20 ms audio loop on an RTSP control round-trip.
                            scope.launch {
                                runCatching {
                                    control.sendModesChanged(
                                        audioEntity = CarPlayAudio.ENTITY_CONTROLLER,
                                        audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER,
                                        speechMode = CarPlayAudio.SPEECH_SPEAKING
                                    )
                                }
                            }
                        }
                        if (hasSpoken) lastSpokenMs = now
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

                val doneAfterReply = hasSpoken && (now - lastSpokenMs >= ASSISTANT_POST_REPLY_MS)
                val timedOutListening = !hasSpoken && (now - startMs >= ASSISTANT_LISTEN_TIMEOUT_MS)
                if (doneAfterReply || timedOutListening) break
            }
        } catch (_: CancellationException) {
            // Cancelled by a newer assistant press or session shutdown.
        } catch (e: Exception) {
            log("Assistant audio ended: ${e.message}")
        } finally {
            ready.complete(Unit)
            activeVoiceChannel.compareAndSet(voiceSink, null)
            promptForward.close()
            encoder?.close()
            stream?.let { closeStreamSafely(it) }
            runCatching { micOut?.close() }
            runCatching { micPipe?.close() }
            decoder?.close()
            runCatching { svc.closeMicInjection() }
            runCatching {
                withContext(NonCancellable) {
                    control.sendModesChanged(
                        audioEntity = CarPlayAudio.ENTITY_CONTROLLER,
                        audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER,
                        speechMode = CarPlayAudio.SPEECH_NONE
                    )
                }
            }
            log("Assistant audio ended")
        }
    }

    /**
     * Routes confirmed VoIP calls (MODE_IN_COMMUNICATION settled after 700 ms, catching Wi-Fi
     * calling too) over CarPlay type-100 telephony. Cellular calls (MODE_IN_CALL) stay on Bluetooth
     * hands-free so a call is never left silent.
     */
    private suspend fun monitorVoipCalls(svc: ICarDisplayService, choice: AudioStreamChoice) {
        while (scope.isActive && !closed) {
            if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION && activeVoiceChannel.get() == null) {
                delay(CALL_MODE_SETTLE_MS)
                if (audioManager.mode == AudioManager.MODE_IN_COMMUNICATION && activeVoiceChannel.get() == null) {
                    runVoipCallSession(svc, choice)
                }
            }
            delay(CALL_POLL_MS)
        }
    }

    private suspend fun runVoipCallSession(svc: ICarDisplayService, choice: AudioStreamChoice) {
        val fmt = choice.format
        val downlinkPfd = openCaptureSafely(svc, CHANNEL_VOIP_DOWNLINK, fmt.sampleRate, fmt.channels) ?: return
        var micPipe: ParcelFileDescriptor? = null
        var micOut: ParcelFileDescriptor.AutoCloseOutputStream? = null
        var decoder: AudioFrameDecoder? = null
        var stream: ActiveAudioStream? = null
        var encoder: AudioFrameEncoder? = null

        try {
            decoder = AudioFrameDecoder(fmt) { pcm -> runCatching { micOut?.write(pcm) } }
            micPipe = svc.openMicInjection(UID_PRESET_VOICE_COMMUNICATION, decoder.outputSampleRate, 1)
                ?: return
            micOut = ParcelFileDescriptor.AutoCloseOutputStream(micPipe)

            val opened = openStreamSafely(
                request = AudioStreamRequest(
                    type = choice.type,
                    audioType = choice.audioType,
                    format = fmt,
                    audioLatencyMs = VOICE_LATENCY_MS,
                    wantMicrophone = true
                ),
                onMicFrame = { packet -> decoder.decode(packet.payload) }
            ) ?: return
            stream = opened
            encoder = AudioFrameEncoder(fmt) { frame -> opened.downlink.submitFrame(frame) }
            runCatching {
                control.sendModesChanged(
                    audioEntity = CarPlayAudio.ENTITY_CONTROLLER,
                    audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER,
                    inCall = true
                )
            }
            log("VoIP call audio active (${fmt.codec}@${fmt.sampleRate}Hz)")

            val buf = ByteArray(fmt.samplesPerPacket * fmt.channels * 2)
            ParcelFileDescriptor.AutoCloseInputStream(downlinkPfd).use { input ->
                while (scope.isActive && !closed && audioManager.mode == AudioManager.MODE_IN_COMMUNICATION) {
                    val read = readFully(input, buf)
                    if (read <= 0) break
                    encoder.encode(buf, 0, read)
                }
            }
        } catch (_: CancellationException) {
            // Normal shutdown.
        } catch (e: Exception) {
            log("VoIP call audio stopped: ${e.message}")
        } finally {
            encoder?.close()
            stream?.let { closeStreamSafely(it) }
            runCatching { micOut?.close() }
            runCatching { micPipe?.close() }
            decoder?.close()
            runCatching { downlinkPfd.close() }
            runCatching { svc.closeAudioCapture(CHANNEL_VOIP_DOWNLINK) }
            runCatching { svc.closeMicInjection() }
            runCatching {
                withContext(NonCancellable) {
                    control.sendModesChanged(
                        audioEntity = CarPlayAudio.ENTITY_CONTROLLER,
                        audioPermanentEntity = CarPlayAudio.ENTITY_CONTROLLER,
                        inCall = false
                    )
                }
            }
            log("VoIP call audio ended")
        }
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

    private fun resolveAssistantUid(): Int? {
        val pkg = assistantListener() ?: return null
        return runCatching { context.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull()
    }

    private suspend fun stopAllCapturesLocked() {
        activeVoiceJob.getAndSet(null)?.cancelAndJoin()
        captureJobs.forEach { it.cancel() }
        captureJobs.forEach { runCatching { it.join() } }
        captureJobs = emptyList()
        service?.let { svc ->
            withContext(NonCancellable) {
                runCatching { svc.closeAudioCapture(CHANNEL_MEDIA) }
                runCatching { svc.closeAudioCapture(CHANNEL_PROMPTS) }
                runCatching { svc.closeAudioCapture(CHANNEL_VOIP_DOWNLINK) }
                runCatching { svc.closeMicInjection() }
            }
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
        const val UID_PRESET_VOICE_COMMUNICATION = -1

        const val MEDIA_LATENCY_MS = 1000
        const val VOICE_LATENCY_MS = 240
        const val MEDIA_IDLE_TEARDOWN_MS = 2_500L
        const val PROMPT_TAIL_MS = 600L
        const val ASSISTANT_CHIME_IGNORE_MS = 1_200L
        const val ASSISTANT_LISTEN_TIMEOUT_MS = 20_000L
        const val ASSISTANT_POST_REPLY_MS = 3_500L
        const val SPEECH_PAUSE_HOLD_MS = 600L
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
