package dev.carplaysender.app

import android.media.AudioDeviceInfo
import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCallsTest {
    @Test
    fun onlyAnActiveCallOnThePhoneItselfGoesToTheCar() {
        fun goes(mode: Int = AudioManager.MODE_IN_CALL, device: Int? = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, wanted: Boolean = true) =
            PhoneCalls.goesToCar(mode, device, wanted)
        assertTrue(goes())
        assertTrue(goes(device = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertTrue(goes(device = null))
        assertFalse(goes(wanted = false))
        assertFalse(goes(mode = AudioManager.MODE_RINGTONE))
        assertFalse(goes(mode = AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(goes(device = AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertFalse(goes(device = AudioDeviceInfo.TYPE_WIRED_HEADSET))
    }
}
