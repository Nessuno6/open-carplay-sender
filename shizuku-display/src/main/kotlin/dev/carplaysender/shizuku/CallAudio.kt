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
import android.telecom.TelecomManager

/**
 * The sound of a mobile call: what the other person says, and a way to speak to them. Android offers this to system
 * apps through AudioManager, which fails here because it asks for the wrong app's name. So this builds the same itself.
 */
@SuppressLint("MissingPermission", "PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi") // the shell user may
internal class CallAudio(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)

    fun isInterceptable(): Boolean = AudioManager::class.java.getMethod("isPstnCallAudioInterceptable").invoke(audio) as Boolean

    /** Whether a mobile call is going on that may use the car. Never an emergency call, where nothing may go wrong. */
    fun canCarry(): Boolean {
        if (audio.mode != AudioManager.MODE_IN_CALL) return false
        val emergency = TelecomManager::class.java.getMethod("isInEmergencyCall").invoke(context.getSystemService(TelecomManager::class.java)) as Boolean
        val interceptable = isInterceptable()
        if (emergency || !interceptable) ServiceLog.i(TAG, "The call stays on the phone (emergency $emergency, allowed by the phone $interceptable)")
        return !emergency && interceptable
    }

    fun openFromCaller(rate: Int, channels: Int, redirection: Int? = MOBILE, source: Int = MediaRecorder.AudioSource.VOICE_DOWNLINK): AudioRecord {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(if (channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO).build()
        val builder = AudioRecord.Builder().setContext(context).setAudioSource(source).setAudioFormat(format)
        if (redirection != null) redirect(builder, redirection)
        return builder.build()
    }

    fun openToCaller(rate: Int, channels: Int, redirection: Int? = MOBILE, attributes: AudioAttributes = assistantAttributes()): AudioTrack {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO).build()
        val builder = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) builder.setContext(context)
        if (redirection != null) redirect(builder, redirection)
        return builder.build()
    }

    private fun assistantAttributes(): AudioAttributes {
        val builder = AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        AudioAttributes.Builder::class.java.getMethod("setSystemUsage", Int::class.java).invoke(builder, USAGE_CALL_ASSISTANT)
        return builder.build()
    }

    private fun redirect(builder: Any, mode: Int) {
        builder.javaClass.getMethod("setCallRedirectionMode", Int::class.java).invoke(builder, mode)
    }

    /** The way that reached the other person in a test with the phone's microphone off. */
    fun openVoiceToCaller(rate: Int, channels: Int): AudioTrack {
        val toCall = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_TELEPHONY }
            ?: return openToCaller(rate, channels)
        val voice = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val track = openToCaller(rate, channels, redirection = null, voice)
        if (track.setPreferredDevice(toCall)) return track
        track.release()
        return openToCaller(rate, channels)
    }

    private val system = Class.forName("android.media.AudioSystem")
    private fun isMicrophoneOff() = system.getMethod("isMicrophoneMuted").invoke(null) == true
    private var mute: MuteWatch? = null

    /** The phone's own microphone goes off, or the other person would hear the car twice. Pass the result to the others. */
    @Synchronized
    fun startSpeaking(): MuteWatch {
        // Past AudioManager, so that the call screen's Mute button stays as it is where Android tells them apart.
        return MuteWatch(::isMicrophoneOff, { audio.isMicrophoneMute }, { system.getMethod("muteMicrophone", Boolean::class.java).invoke(null, true) })
            .also { mute = it }
    }

    /** Whether the other person may hear the car now. Ask several times a second. */
    @Synchronized
    fun mayBeHeard(watch: MuteWatch): Boolean {
        if (mute !== watch) return false // just ended
        val before = watch.isMuted
        val first = !watch.hasStarted
        watch.check()
        if (first || watch.isMuted != before) ServiceLog.i(TAG, "The phone's microphone is off ${isMicrophoneOff()}, muted by the user ${watch.isMuted}, Mute button ${if (watch.isBlind) "cannot be seen" else "can be seen"}")
        return !watch.isMuted
    }

    /** Does nothing if another call has started meanwhile. */
    @Synchronized
    fun stopSpeaking(watch: MuteWatch) {
        if (mute !== watch) return
        mute = null
        setMicrophoneMute(watch.isMuted && audio.mode == AudioManager.MODE_IN_CALL)
    }

    private fun setMicrophoneMute(on: Boolean) {
        runCatching { audio.isMicrophoneMute = on }.onFailure { ServiceLog.w(TAG, "Could not set the phone's microphone", it) }
    }

    private var volumeBefore: Int? = null
    private var silentPieces = 0

    /** Silences the phone itself, or the user would hear the other person twice. */
    @Synchronized
    fun silencePhone() {
        silentPieces = 0
        val before = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        volumeBefore = before
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_VOICE_CALL, AudioManager.ADJUST_MUTE, 0)
            val muted = audio.isStreamMute(AudioManager.STREAM_VOICE_CALL)
            if (!muted) audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, audio.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL), 0)
            ServiceLog.i(TAG, "The phone's own sound: muted $muted, volume ${audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}, before $before")
        } catch (e: RuntimeException) { // then the user hears it twice
            ServiceLog.w(TAG, "Could not silence the phone", e)
        }
    }

    /** Looks at what comes from the call. If silencing the phone took the sound away for the car too, that is undone. */
    @Synchronized
    fun onHeard(pcm: ByteArray, length: Int) {
        if (volumeBefore == null) return
        if ((0 until length).any { pcm[it] != 0.toByte() }) { silentPieces = 0; return }
        if (++silentPieces < SILENT_PIECES) return
        ServiceLog.i(TAG, "Nothing at all comes from the call, so the phone may sound again")
        unsilencePhone()
    }

    @Synchronized
    fun unsilencePhone() {
        val before = volumeBefore ?: return
        volumeBefore = null
        try {
            unmuteCalls()
            if (audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) < before) audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, before, 0)
        } catch (e: RuntimeException) {
            ServiceLog.w(TAG, "Could not turn the phone's sound on again", e)
        }
    }

    private fun unmuteCalls() {
        if (audio.isStreamMute(AudioManager.STREAM_VOICE_CALL)) audio.adjustStreamVolume(AudioManager.STREAM_VOICE_CALL, AudioManager.ADJUST_UNMUTE, 0)
    }

    /** Puts microphone and earpiece right, in case an earlier service died during a call. Nobody mutes them between calls. */
    fun recover() {
        if (audio.mode != AudioManager.MODE_NORMAL) return
        runCatching {
            if (isMicrophoneOff()) {
                ServiceLog.i(TAG, "Turning the phone's microphone on again")
                setMicrophoneMute(false) // Android keeps it off if the user's privacy setting says so
            }
            unmuteCalls()
        }.onFailure { ServiceLog.w(TAG, "Could not check the phone's microphone", it) }
    }

    /** At once, because this process is about to end. */
    fun restore() {
        mute?.let(::stopSpeaking)
        unsilencePhone()
    }

    companion object {
        private const val TAG = "CallAudio"
        // Of AudioManager and AudioAttributes, where they are hidden.
        const val MOBILE = 1
        const val INTERNET = 2
        private const val USAGE_CALL_ASSISTANT = 17
        /** Of 20 ms: six seconds. */
        private const val SILENT_PIECES = 300
    }
}
