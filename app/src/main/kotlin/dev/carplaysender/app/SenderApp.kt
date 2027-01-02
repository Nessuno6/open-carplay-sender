package dev.carplaysender.app

import android.app.Application
import dev.carplaysender.app.update.AppUpdater
import dev.carplaysender.shizuku.ShizukuAccess

/** Open for tests, which replace the start-up work. */
open class SenderApp : Application() {
    val diagnostics by lazy { DiagnosticLogStore(this) }
    val controller by lazy { SenderController(this, shizuku, diagnostics) }
    val shizuku by lazy { ShizukuAccess(this, BuildConfig.DEBUG) }
    val updater by lazy { AppUpdater(this) }

    override fun onCreate() {
        super.onCreate()
        diagnostics.installCrashHandler()
        diagnostics.recordAppStart()
        // Keep Shizuku binder listeners and CarDisplayService connected for the app's lifetime
        // so the launcher, virtual display, and Bluetooth MAC are always ready before connecting.
        shizuku.open()
        controller.observeShizukuLog()
        controller.observeShizukuBluetoothAddress()
        controller.observeCallAccess()
        updater.schedulePeriodicChecks()
    }
}
