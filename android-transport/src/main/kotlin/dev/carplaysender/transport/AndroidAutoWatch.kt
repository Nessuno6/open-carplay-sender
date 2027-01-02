package dev.carplaysender.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build

/**
 * Writes to the log whether Android Auto is connected to a car. Many head units offer both, and when the phone's
 * Android Auto connects to the same one, it may take the Wi-Fi away from CarPlay. Only looks, and changes nothing.
 */
internal class AndroidAutoWatch(private val context: Context, private val log: (String) -> Unit) : AutoCloseable {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = log("Android Auto changed: ${describe()}")
    }

    init {
        val filter = IntentFilter(CHANGED)
        // Android Auto's own app sends it.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    fun describe(): String = try {
        context.contentResolver.query(Uri.parse("content://androidx.car.app.connection"), arrayOf(COLUMN), null, null, null)?.use {
            val column = it.getColumnIndex(COLUMN)
            if (column < 0 || !it.moveToFirst()) null else when (val state = it.getInt(column)) {
                0 -> "not connected"
                1 -> "runs in the car itself"
                2 -> "connected to a car"
                else -> "state $state"
            }
        } ?: "unknown"
    } catch (e: RuntimeException) { // another app's data
        "unknown"
    }

    override fun close() {
        runCatching { context.unregisterReceiver(receiver) }
    }

    private companion object {
        const val CHANGED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
        const val COLUMN = "CarConnectionState"
    }
}
