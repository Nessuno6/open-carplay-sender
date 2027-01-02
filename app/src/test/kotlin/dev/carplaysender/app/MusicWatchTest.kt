package dev.carplaysender.app

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class MusicWatchTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val lines = mutableListOf<String>()

    private fun send(intent: Intent) {
        context.sendBroadcast(intent)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun tellsWhatMayHaveStoppedTheMusic() {
        MusicWatch(context, emptyFlow(), lines::add).use { watch ->
            watch.onCarInput(HidInputEvent.Button(CarButton.PAUSE, pressed = true))
            watch.onCarInput(HidInputEvent.Button(CarButton.PAUSE, pressed = false))
            watch.onCarInput(HidInputEvent.Button(CarButton.SELECT, pressed = true))
            send(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            send(Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED).putExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTING))
            send(Intent(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED).putExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED))
        }
        send(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY)) // closed, so nothing more
        assertEquals(
            listOf(
                "The car pressed PAUSE",
                "Android tells apps to pause, because the sound lost its speaker or headphones",
                "Bluetooth music: disconnected"
            ),
            lines
        )
    }

    @Test
    fun tellsWhetherSomeoneTouchedTheCarScreenJustBefore() {
        assertEquals("Spotify is paused (last touch in the car 400 ms ago)", MusicWatch.describe(false, "Spotify", 1_000, 1_400))
        assertEquals("The player plays (no touch in the car yet)", MusicWatch.describe(true, "", 0, 1_400))
    }
}
