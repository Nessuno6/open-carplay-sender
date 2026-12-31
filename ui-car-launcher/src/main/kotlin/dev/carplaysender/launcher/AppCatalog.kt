package dev.carplaysender.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** The phone's launchable apps and which of them are for maps or music. */
class AppCatalog private constructor(val apps: List<CarApp>, private val mapPackages: Set<String>, private val musicPackages: Set<String>) {
    private val byPackage = apps.associateBy { it.packageName }
    val mapApps: List<CarApp> = ranked(mapPackages, PREFERRED_MAPS)
    val musicApps: List<CarApp> = ranked(musicPackages, PREFERRED_MUSIC)

    fun find(packageName: String?): CarApp? = byPackage[packageName]
    fun mapApp(settings: CarSettings): CarApp? = find(settings.mapApp) ?: mapApps.firstOrNull()
    fun musicApp(settings: CarSettings): CarApp? = find(settings.musicApp) ?: musicApps.firstOrNull()

    private fun ranked(packages: Set<String>, preferred: List<String>) =
        apps.filter { it.packageName in packages }.sortedBy { app -> preferred.indexOf(app.packageName).let { if (it < 0) preferred.size else it } }

    companion object {
        private const val ICON_PX = 192
        private val PREFERRED_MAPS = listOf("com.google.android.apps.maps", "com.waze")
        private val PREFERRED_MUSIC = listOf("com.spotify.music", "com.google.android.apps.youtube.music", "com.sec.android.app.music")

        private val _current = MutableStateFlow<AppCatalog?>(null)
        /** Shared by all windows, because the icons take tens of megabytes. */
        val current: StateFlow<AppCatalog?> = _current.asStateFlow()

        suspend fun refresh(context: Context): AppCatalog = load(context).also { _current.value = it }

        fun release() { _current.value = null }

        private suspend fun load(context: Context): AppCatalog = withContext(Dispatchers.IO) {
            val packages = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = packages.queryIntentActivities(launcher, 0)
                .filter { it.activityInfo.packageName != context.packageName }
                .distinctBy { it.activityInfo.packageName }
                .mapNotNull {
                    try {
                        CarApp(it.loadLabel(packages).toString(), it.activityInfo.packageName, it.activityInfo.name,
                            it.loadIcon(packages).toBitmap(ICON_PX, ICON_PX).asImageBitmap())
                    } catch (e: Exception) { // labels and icons come from other apps, and one bad icon must not end a drive
                        Log.w("AppCatalog", "Left out ${it.activityInfo.packageName}", e)
                        null
                    }
                }
                .sortedBy { it.label.lowercase() }
            val maps = packages.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=home")), PackageManager.MATCH_ALL)
            val music = packages.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
            AppCatalog(apps, maps.map { it.activityInfo.packageName }.toSet(), music.map { it.serviceInfo.packageName }.toSet())
        }
    }
}
