package dev.carplaysender.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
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

    /**
     * Turns the phone's own microphone off, or the other person would hear the car twice. This goes past AudioManager,
     * so that the call screen's Mute button does not change, and [isMutedByUser] still tells what the user wants.
     */
    fun keepPhoneMicrophoneOff() {
        val system = Class.forName("android.media.AudioSystem")
        if (system.getMethod("isMicrophoneMuted").invoke(null) == true) return
        system.getMethod("muteMicrophone", Boolean::class.java).invoke(null, true)
    }

    /** The Mute button of the call screen. */
    val isMutedByUser: Boolean get() = audio.isMicrophoneMute

    /** Undoes [keepPhoneMicrophoneOff], unless the user has muted the call. Harmless at any time. */
    fun restorePhoneMicrophone() {
        runCatching { if (!isMutedByUser) audio.isMicrophoneMute = false }
            .onFailure { ServiceLog.w(TAG, "Could not turn the phone's microphone on again", it) }
    }

    companion object {
        private const val TAG = "CallAudio"
        // Of AudioManager and AudioAttributes, where they are hidden.
        const val MOBILE = 1
        const val INTERNET = 2
        private const val USAGE_CALL_ASSISTANT = 17
    }
}
