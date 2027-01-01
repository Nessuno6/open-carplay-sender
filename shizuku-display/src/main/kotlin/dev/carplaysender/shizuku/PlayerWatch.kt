package dev.carplaysender.shizuku

import android.content.Context
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Logs for a while which apps play what, and where, after an assistant was started. An assistant that
 * picks an output of its own, such as a hands-free car kit, is not captured for the car, and only this shows it.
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
    private val stop = Runnable { audio.unregisterAudioPlaybackCallback(callback) }

    fun start() {
        // Only for the log, so nothing that goes wrong here may reach the service.
        handler.post { runCatching(::watch).onFailure { ServiceLog.w(TAG, "Cannot see what plays", it) } }
    }

    private fun watch() {
        handler.removeCallbacks(stop)
        audio.unregisterAudioPlaybackCallback(callback)
        seen.clear()
        ServiceLog.i(TAG, "Audio mode ${audio.mode}, communication device ${audio.communicationDevice?.type}")
        audio.registerAudioPlaybackCallback(callback, handler)
        audio.activePlaybackConfigurations.forEach(::report)
        handler.postDelayed(stop, WATCH_MS)
    }

    private fun report(config: AudioPlaybackConfiguration) {
        val uid = hidden(config, "getClientUid") as? Int
        val app = uid?.let { context.packageManager.getNameForUid(it) } ?: "?"
        val device = hidden(config, "getAudioDeviceInfo")?.let { (it as android.media.AudioDeviceInfo).type }
        val line = "$app plays usage=${config.audioAttributes.usage} content=${config.audioAttributes.contentType} on device type $device, state ${hidden(config, "getPlayerState")}"
        if (seen.size < MOST && seen.add(line)) ServiceLog.i(TAG, line)
    }

    private fun hidden(config: AudioPlaybackConfiguration, method: String): Any? =
        runCatching { AudioPlaybackConfiguration::class.java.getMethod(method).invoke(config) }.getOrNull()

    private companion object {
        const val TAG = "PlayerWatch"
        const val WATCH_MS = 30_000L
        const val MOST = 40
    }
}
