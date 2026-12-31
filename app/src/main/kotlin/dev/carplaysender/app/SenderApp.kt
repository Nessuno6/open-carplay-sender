package dev.carplaysender.app

import android.app.Application
import dev.carplaysender.app.update.AppUpdater
import dev.carplaysender.shizuku.ShizukuAccess

class SenderApp : Application() {
    val controller by lazy { SenderController(this, shizuku) }
    val shizuku by lazy { ShizukuAccess(this, BuildConfig.DEBUG) }
    val updater by lazy { AppUpdater(this) }

    override fun onCreate() {
        super.onCreate()
        updater.schedulePeriodicChecks()
    }
}
