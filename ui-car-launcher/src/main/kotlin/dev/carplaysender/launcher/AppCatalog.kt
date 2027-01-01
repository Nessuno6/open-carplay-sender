package dev.carplaysender.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** The phone's launchable apps and which of them are for maps or music. */
class AppCatalog internal constructor(
    val apps: List<CarApp>,
    private val mapPackages: Set<String>,
    private val musicPackages: Set<String>,
    defaultPhone: String? = null,
    defaultMessages: String? = null,
    defaultBrowser: String? = null
) {
    private val byPackage = apps.associateBy { it.packageName }
    val mapApps: List<CarApp> = ranked(mapPackages, PREFERRED_MAPS)
    val musicApps: List<CarApp> = ranked(musicPackages, PREFERRED_MUSIC)

    fun find(packageName: String?): CarApp? = byPackage[packageName]
    fun mapApp(settings: CarSettings): CarApp? = find(settings.mapApp) ?: mapApps.firstOrNull()
    fun musicApp(settings: CarSettings): CarApp? = find(settings.musicApp) ?: musicApps.firstOrNull()

    val phoneApp: CarApp? = firstInstalled(PREFERRED_PHONE, defaultPhone)
    private val messagesApp: CarApp? = firstInstalled(PREFERRED_MESSAGES, defaultMessages)
    private val pinned = listOfNotNull(phoneApp, messagesApp, firstInstalled(PREFERRED_BROWSER, defaultBrowser)).distinct()

    /** The app for an address the car asks to show, such as `mobilephone:` from its phone button. */
    fun appFor(carUrl: String, settings: CarSettings): CarApp? = when (carUrl.substringBefore(':').lowercase()) {
        "mobilephone", "tel" -> phoneApp
        "maps" -> mapApp(settings)
        "music", "nowplaying" -> musicApp(settings)
        "messages", "sms" -> messagesApp
        else -> null
    }

    private fun firstInstalled(preferred: List<String>, default: String?) = (listOfNotNull(default) + preferred).firstNotNullOfOrNull(::find)

    /** Phone, messages and browser for the taskbar: the ones the user made the default, else Samsung's, else Google's. */
    fun pinnedApps(settings: CarSettings): List<CarApp> = pinned.filter { it.packageName !in settings.hiddenApps }

    private fun ranked(packages: Set<String>, preferred: List<String>) =
        apps.filter { it.packageName in packages }.sortedBy { app -> preferred.indexOf(app.packageName).let { if (it < 0) preferred.size else it } }

    companion object {
        private const val ICON_PX = 192
        private val PREFERRED_PHONE = listOf("com.samsung.android.dialer", "com.google.android.dialer")
        private val PREFERRED_MESSAGES = listOf("com.samsung.android.messaging", "com.google.android.apps.messaging")
        private val PREFERRED_BROWSER = listOf("com.sec.android.app.sbrowser", "com.android.chrome")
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
                .plus(CarApp("Favourites", FAVOURITES_APP, FavouritesActivity::class.java.name, favouritesIcon(ICON_PX)))
                .sortedBy { it.label.lowercase() }
            val maps = packages.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=home")), PackageManager.MATCH_ALL)
            val music = packages.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0)
            val browser = packages.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE), PackageManager.MATCH_DEFAULT_ONLY)
            AppCatalog(
                apps, maps.map { it.activityInfo.packageName }.toSet(), music.map { it.serviceInfo.packageName }.toSet(),
                defaultPhone = context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage,
                defaultMessages = Telephony.Sms.getDefaultSmsPackage(context),
                defaultBrowser = browser?.activityInfo?.packageName
            )
        }
    }
}
