package dev.carplaysender.app

import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.dashboard.style.AppIcon
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import dev.carplaysender.protocol.api.SessionStage
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps a session alive while the app is in the background. */
class SenderService : Service() {
    private val scope = MainScope()
    private var session: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = (application as SenderApp).controller
        val target = intent?.let(::readTarget)
        if (target == null) { // Stop, from the app or the notification
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "CarPlay session", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification(target.name), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)

        val previous = session
        session = scope.launch {
            previous?.cancelAndJoin()
            val status = launch {
                controller.stage.map(::describe).distinctUntilChanged().collect {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(it))
                }
            }
            // Without a cable, the CPU would otherwise suspend soon after the screen turns off.
            val awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarPlaySender:session")
            awake.acquire()
            val run = launch { controller.run(target) }
            // The car's Bluetooth link says nothing about whether it is still there: cars close it
            // once CarPlay runs over Wi-Fi. So a session the user did not start ends when it stays
            // without a picture.
            val giveUp = if (!intent.getBooleanExtra("automatic", false)) null else launch {
                controller.stage.map { it is SessionStage.Streaming }.distinctUntilChanged().collectLatest { streaming ->
                    if (!streaming) {
                        delay(GIVE_UP_MS)
                        controller.logAutoConnect("No CarPlay for a while; waiting for the next Bluetooth connection")
                        run.cancel()
                    }
                }
            }
            try {
                run.join()
            } finally {
                giveUp?.cancel()
                awake.release()
            }
            status.cancel()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, PhoneActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SenderService::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(AppIcon.CAR.id(CarPreferences.get(this).settings.value.style, on = true))
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "session"
        private const val NOTIFICATION = 1
        /** How long an automatic session may go without a picture, e.g. after the car was switched off. */
        private const val GIVE_UP_MS = 3 * 60_000L

        /** @param automatic the user did not ask for it, so it ends by itself when the car is gone */
        fun start(context: Context, target: Target, automatic: Boolean = false) {
            context.startForegroundService(Intent(context, SenderService::class.java).apply {
                putExtra("name", target.name)
                putExtra("automatic", automatic)
                when (target) {
                    is Target.Bluetooth -> putExtra("address", target.address)
                    is Target.Lan -> putExtra("host", target.host).putExtra("port", target.port)
                    Target.PairNewCar -> putExtra("mode", "pair")
                }
            })
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SenderService::class.java))
        }

        private fun readTarget(intent: Intent): Target? {
            if (intent.getStringExtra("mode") == "pair") return Target.PairNewCar
            val name = intent.getStringExtra("name") ?: return null
            intent.getStringExtra("address")?.let { return Target.Bluetooth(name, it) }
            return intent.getStringExtra("host")?.let { Target.Lan(name, it, intent.getIntExtra("port", 7000)) }
        }
    }
}

/** One short line for the notification and the app's header. */
fun describe(stage: SessionStage): String = when (stage) {
    SessionStage.Idle -> "Not connected"
    is SessionStage.BluetoothIap2 -> stage.detail
    is SessionStage.WifiHandoff -> "Joining the car's Wi-Fi"
    is SessionStage.Discovering -> "Looking for head units"
    is SessionStage.Pairing -> "Pairing"
    is SessionStage.RtspSetup -> "Starting the session"
    is SessionStage.Streaming -> "Connected"
    is SessionStage.Error -> if (stage.recoverable) "Trying again: ${stage.reason}" else stage.reason
}
