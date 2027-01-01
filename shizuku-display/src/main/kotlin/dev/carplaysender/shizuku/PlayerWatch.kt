package dev.carplaysender.shizuku

import android.content.Context
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Logs for a while which apps play and record what, and where, after an assistant was started. An assistant that
 * picks an output or a microphone of its own, such as a hands-free car kit, misses the car's, and only this shows it.
 */
internal class PlayerWatch(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val seen = HashSet<String>()
    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            runCatching { configs.forEach(::report) }
        }
    }
    /** Who records now, by what the log says of it. */
    private var recording = emptySet<String>()
    private val recorders = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
            runCatching { reportRecorders(configs) }
        }
    }
    private val stop = Runnable {
        audio.unregisterAudioPlaybackCallback(callback)
        audio.unregisterAudioRecordingCallback(recorders)
    }

    fun start() {
        // Only for the log, so nothing that goes wrong here may reach the service.
        handler.post { runCatching(::watch).onFailure { ServiceLog.w(TAG, "Cannot see what plays", it) } }
    }

    private fun watch() {
        handler.removeCallbacks(stop)
        stop.run()
        seen.clear()
        recording = emptySet()
        ServiceLog.i(TAG, "Audio mode ${audio.mode}, communication device ${audio.communicationDevice?.type}")
        audio.registerAudioPlaybackCallback(callback, handler)
        audio.activePlaybackConfigurations.forEach(::report)
        audio.registerAudioRecordingCallback(recorders, handler)
        reportRecorders(audio.activeRecordingConfigurations)
        handler.postDelayed(stop, WATCH_MS)
    }

    private fun report(config: AudioPlaybackConfiguration) {
        val app = app(hidden(config, "getClientUid") as? Int)
        val device = hidden(config, "getAudioDeviceInfo")?.let { (it as android.media.AudioDeviceInfo).type }
        val line = "$app plays usage=${config.audioAttributes.usage} content=${config.audioAttributes.contentType} on device type $device, state ${hidden(config, "getPlayerState")}"
        if (seen.size < MOST && seen.add(line)) ServiceLog.i(TAG, line)
    }

    private fun reportRecorders(configs: List<AudioRecordingConfiguration>) {
        val now = configs.mapTo(LinkedHashSet()) { config ->
            "${app(hidden(config, "getClientUid") as? Int)}, source ${config.clientAudioSource}, ${config.clientFormat.sampleRate} Hz, " +
                "from device type ${config.audioDevice?.type}" + if (config.isClientSilenced) ", silenced by Android" else ""
        }
        for (line in now - recording) ServiceLog.i(TAG, "Records: $line")
        for (line in recording - now) ServiceLog.i(TAG, "Stopped recording: $line")
        recording = now
    }

    private fun app(uid: Int?): String = uid?.let { context.packageManager.getNameForUid(it) } ?: "uid $uid"

    private fun hidden(config: Any, method: String): Any? = runCatching { config.javaClass.getMethod(method).invoke(config) }.getOrNull()

    private companion object {
        const val TAG = "PlayerWatch"
        const val WATCH_MS = 30_000L
        const val MOST = 40
    }
}
