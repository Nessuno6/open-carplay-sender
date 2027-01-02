package dev.carplaysender.app

import android.media.AudioDeviceInfo
import android.media.AudioManager

/** When a normal phone call goes to the car over CarPlay. */
internal object PhoneCalls {
    /** @param device what the call plays on, null if Android does not say */
    fun goesToCar(mode: Int, device: Int?, wanted: Boolean): Boolean =
        wanted && mode == AudioManager.MODE_IN_CALL && (device == null || device in OF_THE_PHONE)

    /** One on a headset or on the car's Bluetooth stays there. */
    private val OF_THE_PHONE = setOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
}
