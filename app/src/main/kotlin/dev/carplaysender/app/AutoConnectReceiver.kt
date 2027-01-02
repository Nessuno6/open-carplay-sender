package dev.carplaysender.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Starts CarPlay when a car used before connects over Bluetooth. Until then the phone offers the car
 * no CarPlay, so the car would keep using it as a plain phone and music player.
 *
 * Android wakes the app for this event and lets it start its foreground service from the background.
 */
class AutoConnectReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission") // checked before the name is read
    override fun onReceive(context: Context, intent: Intent) {
        // Only the system can send this action, although the receiver has to be exported.
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val device = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return
        val controller = (context.applicationContext as SenderApp).controller
        if (!controller.shouldAutoConnect(device.address)) return
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        try {
            SenderService.start(context, Target.Bluetooth(device.name ?: device.address, device.address), automatic = true)
            controller.logAutoConnect("A known car connected over Bluetooth; starting CarPlay")
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException
            controller.logAutoConnect("Android did not let the app start by itself: ${e.message}")
        } catch (e: SecurityException) { // a permission was just taken away
            controller.logAutoConnect("The app may not start by itself: ${e.message}")
        }
    }
}
