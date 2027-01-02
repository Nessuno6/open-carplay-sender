package dev.carplaysender.app

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import dev.carplaysender.protocol.iap2.TrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Writes to the log when music starts or stops during a session, and what may have stopped it: the user,
 * a button of the car, or Bluetooth, over which a car can pause the phone's music as well. Changes nothing.
 */
internal class MusicWatch(private val context: Context, track: Flow<TrackInfo?>, private val log: (String) -> Unit) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var lastTouchMs = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> log("Android tells apps to pause, because the sound lost its speaker or headphones")
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> log(
                    "Bluetooth music: " + when (val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                        BluetoothProfile.STATE_CONNECTED -> "connected"
                        BluetoothProfile.STATE_DISCONNECTED -> "disconnected"
                        BluetoothProfile.STATE_CONNECTING, BluetoothProfile.STATE_DISCONNECTING -> return
                        else -> "state $state"
                    }
                )
            }
        }
    }

    init {
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY).apply { addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) }
        // Only the system may send these, and it reaches a receiver that is not exported all the same.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED) else context.registerReceiver(receiver, filter)
        scope.launch {
            track.map { it?.playing to it?.appName }.distinctUntilChanged().collect { (playing, app) ->
                if (playing != null) log(describe(playing, app.orEmpty(), lastTouchMs, System.currentTimeMillis()))
            }
        }
    }

    fun onCarInput(event: HidInputEvent) {
        if (event is HidInputEvent.Button) {
            if (event.pressed && event.key in MUSIC_BUTTONS) log("The car pressed ${event.key}")
            if (event.key in MUSIC_BUTTONS) return // these often come from the car itself, not from a finger
        }
        lastTouchMs = System.currentTimeMillis()
    }

    override fun close() {
        scope.cancel()
        runCatching { context.unregisterReceiver(receiver) }
    }

    companion object {
        private val MUSIC_BUTTONS = setOf(CarButton.PLAY, CarButton.PAUSE, CarButton.PLAY_PAUSE, CarButton.NEXT_TRACK, CarButton.PREV_TRACK)

        fun describe(playing: Boolean, app: String, lastTouchMs: Long, nowMs: Long): String {
            val touched = if (lastTouchMs == 0L) "no touch in the car yet" else "last touch in the car ${nowMs - lastTouchMs} ms ago"
            return "${app.ifEmpty { "The player" }} ${if (playing) "plays" else "is paused"} ($touched)"
        }
    }
}
