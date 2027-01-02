package dev.carplaysender.shizuku

import android.annotation.SuppressLint
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Binder
import android.os.ParcelFileDescriptor
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Shell-privileged audio capture (media, navigation prompts, VoIP downlink) and microphone
 * injection (assistant by UID, or VoIP by capture preset) via Android's [AudioPolicy].
 *
 * Lifecycle is intentionally independent of the virtual display so audio survives display resets.
 */
@SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
internal class CarAudioBridge(private val shell: Context) {
    private val audioManager = shell.getSystemService(AudioManager::class.java)
    private val captures = HashMap<Int, CaptureSession>()
    private var micInjection: MicInjectionSession? = null
    private var identityInstalled = false
    private val call = CallAudio(shell)

    init {
        call.recover()
    }

    @Synchronized
    fun openCapture(channel: Int, sampleRate: Int, channels: Int): ParcelFileDescriptor = asShell {
        closeCapture(channel)
        ensureShellIdentity()
        if (channel == CHANNEL_CALL) {
            return@asShell startCapture(channel, sampleRate, channels, { call.openFromCaller(sampleRate, channels) }, {}, call::onHeard)
                .also { call.silencePhone() }
        }

        val usages = when (channel) {
            CHANNEL_MEDIA -> intArrayOf(
                AudioAttributes.USAGE_MEDIA,
                AudioAttributes.USAGE_GAME,
                AudioAttributes.USAGE_UNKNOWN
            )
            CHANNEL_PROMPTS -> intArrayOf(
                AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
                AudioAttributes.USAGE_ASSISTANT,
                AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
                AudioAttributes.USAGE_ALARM
            )
            CHANNEL_NOTIFICATIONS -> intArrayOf(
                AudioAttributes.USAGE_NOTIFICATION,
                AudioAttributes.USAGE_NOTIFICATION_EVENT
            )
            CHANNEL_VOIP_DOWNLINK -> intArrayOf(
                AudioAttributes.USAGE_VOICE_COMMUNICATION,
                AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
            )
            CHANNEL_ASSISTANT -> intArrayOf()
            else -> throw IllegalArgumentException("Unknown audio capture channel $channel")
        }

        val ruleBuilder = newMixingRuleBuilder(MIX_ROLE_PLAYERS)
        val addRule = ruleBuilder.javaClass.getMethod("addRule", AudioAttributes::class.java, Int::class.java)
        for (usage in usages) {
            val attrs = AudioAttributes.Builder().setUsage(usage).build()
            addRule.invoke(ruleBuilder, attrs, RULE_MATCH_ATTRIBUTE_USAGE)
        }
        if (channel == CHANNEL_ASSISTANT) {
            // The first matching mix wins, so this gets only what the others do not take, such as speech marked as a call.
            val uids = ASSISTANTS.mapNotNull { runCatching { shell.packageManager.getPackageUid(it, 0) }.getOrNull() }.distinct()
            require(uids.isNotEmpty()) { "No assistant installed" }
            val addMixRule = ruleBuilder.javaClass.getMethod("addMixRule", Int::class.java, Any::class.java)
            for (uid in uids) addMixRule.invoke(ruleBuilder, RULE_MATCH_UID, uid)
        }
        val rule = ruleBuilder.javaClass.getMethod("build").invoke(ruleBuilder)!!

        val channelMask = if (channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()

        val mix = buildAudioMix(rule, format, ROUTE_FLAG_LOOP_BACK, persistent = false)
        val policy = registerPolicy(mix)
        startCapture(channel, sampleRate, channels, { createRecordSink(policy, mix) }, { unregisterPolicy(policy) })
    }

    private fun startCapture(channel: Int, sampleRate: Int, channels: Int, create: () -> AudioRecord, release: () -> Unit, onSound: (ByteArray, Int) -> Unit = { _, _ -> }): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        val session = try {
            CaptureSession(channel, create, release, onSound, writeEnd, sampleRate, channels)
        } catch (e: Throwable) {
            runCatching { readEnd.close() }
            runCatching { writeEnd.close() }
            release()
            throw e
        }
        captures[channel] = session
        session.start()
        ServiceLog.i(TAG, "Started audio capture ch=$channel at ${sampleRate}Hz ${channels}ch")
        return readEnd
    }

    @Synchronized
    fun closeCapture(channel: Int) {
        captures.remove(channel)?.let { stopSoon("capture ch=$channel", it::stop) }
        if (channel == CHANNEL_CALL) call.unsilencePhone()
    }

    /**
     * Android can take many seconds to stop a recorder or player, for instance right after a call, and until then
     * the app would neither play music nor tell the car that the call is over.
     */
    private fun stopSoon(what: String, stop: () -> Unit) {
        thread(name = "car-audio-stop", isDaemon = true) {
            val started = System.nanoTime()
            stop()
            val tookMs = (System.nanoTime() - started) / 1_000_000
            if (tookMs > 1_000) ServiceLog.w(TAG, "Stopping $what took $tookMs ms")
        }
    }

    @Synchronized
    fun openMicInjection(uid: Int, sampleRate: Int, channels: Int): ParcelFileDescriptor = asShell {
        closeMicInjection()
        ensureShellIdentity()
        if (uid == UID_PHONE_CALL) {
            val speaking = call.startSpeaking()
            val end = { call.stopSpeaking(speaking) }
            return@asShell startMic(uid, sampleRate, channels, { call.openVoiceToCaller(sampleRate, channels) }, end, end) { call.mayBeHeard(speaking) }
        }

        val ruleBuilder = newMixingRuleBuilder(MIX_ROLE_INJECTOR)
        if (uid >= 0) {
            // Match assistant by UID so we never register a VOICE_COMMUNICATION preset rule that
            // would collide with cellular call uplink routing and tear down media capture.
            ruleBuilder.javaClass.getMethod("addMixRule", Int::class.java, Any::class.java)
                .invoke(ruleBuilder, RULE_MATCH_UID, uid)
        } else {
            val attrBuilder = AudioAttributes.Builder()
            AudioAttributes.Builder::class.java.getMethod("setCapturePreset", Int::class.java)
                .invoke(attrBuilder, MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            val attrs = attrBuilder.build()
            ruleBuilder.javaClass.getMethod("addRule", AudioAttributes::class.java, Int::class.java)
                .invoke(ruleBuilder, attrs, RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET)
        }
        val rule = ruleBuilder.javaClass.getMethod("build").invoke(ruleBuilder)!!

        val channelMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()

        val mix = buildAudioMix(rule, format, ROUTE_FLAG_LOOP_BACK, persistent = true)
        val policy = registerPolicy(mix)
        startMic(uid, sampleRate, channels, { createTrackSource(policy, mix) }, { unregisterPolicy(policy) })
    }

    /** @param mayBeHeard asked several times a second; while it is false, silence is sent instead */
    private fun startMic(
        uid: Int, sampleRate: Int, channels: Int, create: () -> AudioTrack, release: () -> Unit,
        beforeStop: () -> Unit = {}, mayBeHeard: () -> Boolean = { true }
    ): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        val session = try {
            MicInjectionSession(create, release, beforeStop, mayBeHeard, readEnd, sampleRate, channels)
        } catch (e: Throwable) {
            runCatching { readEnd.close() }
            runCatching { writeEnd.close() }
            release()
            throw e
        }
        micInjection = session
        session.start()
        ServiceLog.i(TAG, "Started mic injection uid=$uid at ${sampleRate}Hz ${channels}ch")
        return writeEnd
    }

    @Synchronized
    fun closeMicInjection() {
        micInjection?.let { stopSoon("the car's microphone", it::stop) }
        micInjection = null
    }

    @Synchronized
    fun closeAll() {
        captures.keys.toList().forEach(::closeCapture)
        closeMicInjection()
        call.restore()
    }

    /**
     * AudioPolicy.createAudioRecordSink / createAudioTrackSource call checkCallingPermission(),
     * which checks the incoming Binder caller (the unprivileged app) unless we clear identity.
     */
    private inline fun <T> asShell(block: () -> T): T {
        val token = Binder.clearCallingIdentity()
        return try {
            block()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    /**
     * AudioFlinger validates uid <-> packageName on AttributionSource.myAttributionSource(), which
     * reads ActivityThread.mInitialApplication. Under Shizuku that defaults to package "android"
     * with uid 2000, causing createAudioRecordSink / createAudioTrackSource to fail with invalid attr.
     */
    private fun ensureShellIdentity() {
        if (identityInstalled) return
        try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val currentThread = activityThreadClass.getMethod("currentActivityThread").invoke(null) ?: return
            val shellApp = ShellApplication(shell)
            activityThreadClass.getDeclaredField("mInitialApplication").apply { isAccessible = true }
                .set(currentThread, shellApp)
            identityInstalled = true
            ServiceLog.i(TAG, "Installed com.android.shell Application identity on ActivityThread")
        } catch (e: Exception) {
            ServiceLog.w(TAG, "Could not set ActivityThread.mInitialApplication", e)
        }
    }

    private fun newMixingRuleBuilder(role: Int): Any {
        val builderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val builder = builderClass.getConstructor().newInstance()
        builderClass.getMethod("setTargetMixRole", Int::class.java).invoke(builder, role)
        return builder
    }

    private fun buildAudioMix(rule: Any, format: AudioFormat, routeFlags: Int, persistent: Boolean): Any {
        val ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val builder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule)
        mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(builder, format)
        mixBuilderClass.getMethod("setRouteFlags", Int::class.java).invoke(builder, routeFlags)
        if (persistent) {
            // Android 17+ keeps LOOP_BACK injector alive across brief pauses without reverting to real mic.
            runCatching {
                mixBuilderClass.getMethod("setPersistent", Boolean::class.java).invoke(builder, true)
                ServiceLog.i(TAG, "Enabled persistent AudioMix for mic injection")
            }
        }
        return mixBuilderClass.getMethod("build").invoke(builder)!!
    }

    private fun registerPolicy(mix: Any): Any {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")
        val builder = policyBuilderClass.getConstructor(Context::class.java).newInstance(shell)
        policyBuilderClass.getMethod("addMix", mixClass).invoke(builder, mix)
        val policy = policyBuilderClass.getMethod("build").invoke(builder)!!

        val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val result = try {
            AudioManager::class.java.getMethod("registerAudioPolicy", policyClass).invoke(audioManager, policy) as Int
        } catch (_: NoSuchMethodException) {
            AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", policyClass)
                .apply { isAccessible = true }.invoke(null, policy) as Int
        }
        check(result == 0) { "registerAudioPolicy returned $result" }
        return policy
    }

    private fun unregisterPolicy(policy: Any) {
        val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        runCatching {
            AudioManager::class.java.getMethod("unregisterAudioPolicyAsync", policyClass).invoke(audioManager, policy)
        }.onFailure {
            runCatching {
                AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", policyClass)
                    .apply { isAccessible = true }.invoke(null, policy)
            }
        }
    }

    private fun createRecordSink(policy: Any, mix: Any): AudioRecord {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val record = policy.javaClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, mix) as? AudioRecord
            ?: throw IllegalStateException("createAudioRecordSink returned null")
        check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord sink failed to initialize (state=${record.state})" }
        return record
    }

    private fun createTrackSource(policy: Any, mix: Any): AudioTrack {
        val mixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val track = policy.javaClass.getMethod("createAudioTrackSource", mixClass).invoke(policy, mix) as? AudioTrack
            ?: throw IllegalStateException("createAudioTrackSource returned null")
        check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack source failed to initialize (state=${track.state})" }
        return track
    }

    private inner class CaptureSession(
        private val channel: Int,
        private val create: () -> AudioRecord,
        private val release: () -> Unit,
        private val onSound: (ByteArray, Int) -> Unit,
        private val writeEnd: ParcelFileDescriptor,
        sampleRate: Int,
        channels: Int
    ) {
        private val running = AtomicBoolean(true)
        // Match r_submix's 1024-frame period for media, or 20ms chunks for voice/prompts.
        private val chunkBytes = (if (channel == CHANNEL_MEDIA) 1024 else sampleRate / 50) * channels * 2
        @Volatile private var record: AudioRecord = create()
        private var worker: Thread? = null

        fun start() {
            worker = thread(name = "car-audio-cap-$channel", isDaemon = true) {
                val out = ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)
                val buf = ByteArray(chunkBytes)
                try {
                    record.startRecording()
                    while (running.get()) {
                        val n = record.read(buf, 0, buf.size)
                        when {
                            n > 0 -> {
                                onSound(buf, n)
                                out.write(buf, 0, n)
                            }
                            n == 0 -> continue
                            else -> {
                                // Cellular calls can tear down submix captures (ERROR_DEAD_OBJECT = -6).
                                // Recreate the sink automatically so media resumes once allowed.
                                ServiceLog.w(TAG, "AudioRecord ch=$channel read returned $n; recreating sink")
                                runCatching { record.stop() }
                                runCatching { record.release() }
                                if (!running.get()) break
                                Thread.sleep(250)
                                if (!running.get()) break
                                record = create()
                                record.startRecording()
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (running.get()) ServiceLog.i(TAG, "Capture pipe ch=$channel closed: ${e.message}")
                } catch (e: Exception) {
                    if (running.get()) ServiceLog.w(TAG, "Capture ch=$channel ended: ${e.message}")
                } finally {
                    runCatching { record.stop() }
                    runCatching { record.release() }
                    runCatching { out.close() }
                    release()
                }
            }
        }

        fun stop() {
            if (!running.getAndSet(false)) return
            runCatching { record.stop() }
            runCatching { writeEnd.close() }
            worker?.interrupt()
        }
    }

    private inner class MicInjectionSession(
        private val create: () -> AudioTrack,
        private val release: () -> Unit,
        private val beforeStop: () -> Unit,
        private val mayBeHeard: () -> Boolean,
        private val readEnd: ParcelFileDescriptor,
        sampleRate: Int,
        channels: Int
    ) {
        private val running = AtomicBoolean(true)
        private val frameBytes = (sampleRate / 50) * channels * 2 // 20 ms chunk
        private val silence = ByteArray(frameBytes)
        private val queue = ArrayBlockingQueue<ByteArray>(8)
        @Volatile private var track: AudioTrack = create()
        private var readerThread: Thread? = null
        private var writerThread: Thread? = null

        fun start() {
            readerThread = thread(name = "car-mic-read", isDaemon = true) {
                val input = ParcelFileDescriptor.AutoCloseInputStream(readEnd)
                try {
                    while (running.get()) {
                        val chunk = ByteArray(frameBytes)
                        var off = 0
                        while (off < chunk.size && running.get()) {
                            val n = input.read(chunk, off, chunk.size - off)
                            if (n < 0) return@thread
                            off += n
                        }
                        if (off == chunk.size) {
                            while (!queue.offer(chunk)) queue.poll()
                        }
                    }
                } catch (_: IOException) {
                    // Pipe closed.
                } finally {
                    running.set(false)
                    runCatching { input.close() }
                }
            }

            writerThread = thread(name = "car-mic-write", isDaemon = true) {
                try {
                    track.play()
                    var pieces = 0
                    var heard = true
                    while (running.get()) {
                        if (pieces++ % CHECK_EVERY == 0) heard = mayBeHeard()
                        // Keep feeding silence on gaps >100 ms so Android never times out the
                        // submix injector (~500 ms) and falls back to the phone's microphone.
                        val data = queue.poll(STARVE_GUARD_MS, TimeUnit.MILLISECONDS) ?: silence
                        val sound = if (heard) data else silence
                        val written = track.write(sound, 0, sound.size)
                        if (written < 0) {
                            ServiceLog.w(TAG, "AudioTrack mic write returned $written; recreating source")
                            runCatching { track.stop() }
                            runCatching { track.release() }
                            if (!running.get()) break
                            Thread.sleep(100)
                            if (!running.get()) break
                            track = create()
                            track.play()
                        }
                    }
                } catch (_: InterruptedException) {
                    // Stopped.
                } catch (e: Exception) {
                    if (running.get()) ServiceLog.w(TAG, "Mic injection ended: ${e.message}")
                } finally {
                    runCatching { track.stop() }
                    runCatching { track.release() }
                    release()
                }
            }
        }

        fun stop() {
            if (!running.getAndSet(false)) return
            beforeStop() // as stopping the player can take long
            runCatching { readEnd.close() }
            runCatching { track.stop() }
            readerThread?.interrupt()
            writerThread?.interrupt()
        }
    }

    private class ShellApplication(private val shell: Context) : Application() {
        init { attachBaseContext(shell) }
        override fun getPackageName(): String = shell.packageName
        override fun getOpPackageName(): String = shell.opPackageName
        override fun getAttributionSource(): AttributionSource = shell.attributionSource
        override fun getApplicationContext(): Context = this
    }

    companion object {
        const val CHANNEL_MEDIA = 0
        const val CHANNEL_PROMPTS = 1
        const val CHANNEL_VOIP_DOWNLINK = 2
        const val CHANNEL_ASSISTANT = 3
        const val CHANNEL_NOTIFICATIONS = 4
        const val CHANNEL_CALL = 5
        /** In place of an app's uid: speaks into the mobile call. */
        const val UID_PHONE_CALL = -2
        /** Pieces of 20 ms between two looks at the Mute button. */
        private const val CHECK_EVERY = 10

        private val ASSISTANTS = listOf("com.google.android.googlequicksearchbox", "com.google.android.apps.bard", "com.samsung.android.bixby.agent")

        private const val TAG = "CarAudioBridge"
        private const val MIX_ROLE_PLAYERS = 0
        private const val MIX_ROLE_INJECTOR = 1
        private const val RULE_MATCH_ATTRIBUTE_USAGE = 0x1
        private const val RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET = 0x2
        private const val RULE_MATCH_UID = 0x4
        private const val ROUTE_FLAG_LOOP_BACK = 0x2
        private const val STARVE_GUARD_MS = 100L
    }
}
