package dev.carplaysender.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds out during a mobile call whether this phone lets us hear the other person and speak to them, which carrying
 * the call over CarPlay needs. It measures only how loud the sound is; nothing of it is kept, logged or sent.
 */
@SuppressLint("MissingPermission") // the shell user has them
internal class CallTest(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val running = AtomicBoolean(false)

    /** Takes about 15 seconds. Returns the flags of [ICarDisplayService.testCall]. */
    fun run(): Int {
        val mode = audio.mode
        if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION) return ICarDisplayService.CALL_TEST_NO_CALL
        if (!running.compareAndSet(false, true)) return ICarDisplayService.CALL_TEST_BUSY
        try {
            val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val toCall = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_TELEPHONY }
            val fromCall = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).any { it.type == AudioDeviceInfo.TYPE_TELEPHONY }
            val interceptable = runCatching { AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(audio) }.getOrElse { "unknown" }
            say("mode $mode, telephony output ${toCall != null}, telephony input $fromCall, interceptable $interceptable, call on device type ${audio.communicationDevice?.type}")

            var result = 0
            val redirect = if (mode == AudioManager.MODE_IN_CALL) REDIRECT_MOBILE else REDIRECT_INTERNET
            if (listen("redirection", MediaRecorder.AudioSource.VOICE_DOWNLINK, redirect)) result = result or ICarDisplayService.CALL_TEST_HEARD
            if (listen("downlink", MediaRecorder.AudioSource.VOICE_DOWNLINK, null)) result = result or ICarDisplayService.CALL_TEST_HEARD
            if (listen("whole call", MediaRecorder.AudioSource.VOICE_CALL, null)) result = result or ICarDisplayService.CALL_TEST_HEARD

            if (beep(1, "redirection", attributes(USAGE_CALL_ASSISTANT), redirect, null)) result = result or ICarDisplayService.CALL_TEST_ONE_BEEP
            Thread.sleep(PAUSE_MS)
            if (toCall == null) return result
            val voice = attributes(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            if (beep(2, "telephony output", voice, null, toCall)) result = result or ICarDisplayService.CALL_TEST_TWO_BEEPS
            Thread.sleep(PAUSE_MS)
            val wasMuted = audio.isMicrophoneMute
            try {
                audio.isMicrophoneMute = true
                if (beep(3, "telephony output, microphone muted", voice, null, toCall)) result = result or ICarDisplayService.CALL_TEST_THREE_BEEPS
            } finally {
                audio.isMicrophoneMute = wasMuted
            }
            return result
        } finally {
            running.set(false)
        }
    }

    /** True if something was heard. */
    private fun listen(way: String, source: Int, redirect: Int?): Boolean {
        var record: AudioRecord? = null
        return try {
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val builder = AudioRecord.Builder().setContext(context).setAudioSource(source).setAudioFormat(format)
            if (redirect != null) setRedirection(builder, redirect)
            val open = builder.build().also { record = it }
            open.startRecording()
            val frame = ShortArray(RATE / 50)
            val loudness = Loudness()
            val end = System.nanoTime() + LISTEN_MS * 1_000_000
            while (System.nanoTime() < end) {
                val read = open.read(frame, 0, frame.size, AudioRecord.READ_NON_BLOCKING)
                if (read < 0) throw IllegalStateException("read returned $read")
                if (read == 0) Thread.sleep(10) else loudness.add(frame, read)
            }
            say("listening by $way: ${loudness.describe()}")
            loudness.heard
        } catch (e: Exception) {
            say("listening by $way failed: ${reason(e)}")
            false
        } finally {
            record?.let { runCatching { it.stop() }; it.release() }
        }
    }

    /** True if Android took the sound. Only the other person can tell whether it arrived. */
    private fun beep(times: Int, way: String, attributes: AudioAttributes, redirect: Int?, device: AudioDeviceInfo?): Boolean {
        var track: AudioTrack? = null
        return try {
            val sound = Loudness.beeps(times, RATE)
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            val builder = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) builder.setContext(context)
            if (redirect != null) setRedirection(builder, redirect)
            val open = builder.build().also { track = it }
            if (device != null) check(open.setPreferredDevice(device)) { "the output was refused" }
            open.play()
            val written = open.write(sound, 0, sound.size)
            val routed = open.routedDevice?.type
            Thread.sleep(DRAIN_MS)
            say("$times beep(s) by $way: wrote $written of ${sound.size}, went to device type $routed")
            written == sound.size && (device == null || routed == device.type)
        } catch (e: Exception) {
            say("$times beep(s) by $way failed: ${reason(e)}")
            false
        } finally {
            track?.let { runCatching { it.stop() }; it.release() }
        }
    }

    private fun attributes(usage: Int): AudioAttributes {
        val builder = AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        if (usage == USAGE_CALL_ASSISTANT) AudioAttributes.Builder::class.java.getMethod("setSystemUsage", Int::class.java).invoke(builder, usage)
        else builder.setUsage(usage)
        return builder.build()
    }

    private fun setRedirection(builder: Any, mode: Int) {
        builder.javaClass.getMethod("setCallRedirectionMode", Int::class.java).invoke(builder, mode)
    }

    private fun reason(e: Exception) = ((e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e).toString().take(200)

    private fun say(what: String) = ServiceLog.i("CallTest", what)

    private companion object {
        const val RATE = 48_000
        const val LISTEN_MS = 2_500L
        const val PAUSE_MS = 1_200L
        /** Until what was written has also been played. */
        const val DRAIN_MS = 400L
        // Of AudioManager and AudioAttributes, where they are hidden.
        const val REDIRECT_MOBILE = 1
        const val REDIRECT_INTERNET = 2
        const val USAGE_CALL_ASSISTANT = 17
    }
}
