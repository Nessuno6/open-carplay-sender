package dev.carplaysender.app.update

import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.dashboard.style.AppIcon
import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.carplaysender.app.BuildConfig
import dev.carplaysender.app.PhoneActivity
import dev.carplaysender.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

data class UpdateRelease(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val isBeta: Boolean,
    val apkUrl: String?,
    val apkName: String?,
    val apkSizeBytes: Long,
    val htmlUrl: String
)

data class UpdateUiState(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val isBeta: Boolean = BuildConfig.IS_BETA,
    val checking: Boolean = false,
    val lastCheckedMs: Long = 0L,
    val available: UpdateRelease? = null,
    val downloadProgress: Float? = null,
    val downloadedApkPath: String? = null,
    val statusMessage: String? = null,
    val error: String? = null
)

/**
 * Semantic version parser & comparator supporting beta/alpha/rc prerelease tags
 * (e.g. `0.2.0-alpha < 0.2.0-beta.1 < 0.2.0-beta.2 < 0.2.0-beta.10 < 0.2.0 < 0.3.0-beta.1`).
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preChannelRank: Int,
    val preNumber: Int
) : Comparable<AppVersion> {

    override fun compareTo(other: AppVersion): Int {
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.preChannelRank }, { it.preNumber })
            .let { return it }
    }

    companion object {
        private val REGEX = Regex("""^v?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([a-zA-Z]+)(?:\.?(\d+))?)?.*$""")

        fun parse(raw: String): AppVersion? {
            val match = REGEX.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: 0
            val patch = match.groupValues[3].toIntOrNull() ?: 0
            val tag = match.groupValues[4].lowercase()
            val num = match.groupValues[5].toIntOrNull() ?: 0
            val rank = when (tag) {
                "" -> 100 // stable release
                "alpha", "a" -> 10
                "beta", "b" -> 20
                "rc" -> 30
                else -> 5
            }
            return AppVersion(major, minor, patch, rank, num)
        }

        fun isNewer(candidate: String, current: String): Boolean {
            val a = parse(candidate) ?: return false
            val b = parse(current) ?: return false
            return a > b
        }
    }
}

/**
 * Checks GitHub Releases (including beta prereleases) every time the app is opened and every 24 hours via WorkManager,
 * notifies the user when a newer beta/release is published, and downloads + triggers APK installation
 * via [FileProvider].
 */
class AppUpdater(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    fun schedulePeriodicChecks() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(CHECK_INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /** Looks for an update without bothering the user if that fails, for example on a car's Wi-Fi. */
    fun checkOnOpen() {
        if (shouldCheckOnOpen(_state.value, System.currentTimeMillis())) checkNow(userInitiated = false)
    }

    fun checkNow(userInitiated: Boolean = true) {
        scope.launch {
            checkForUpdates(userInitiated = userInitiated, notifyOnBackground = false)
        }
    }

    internal suspend fun checkForUpdates(userInitiated: Boolean, notifyOnBackground: Boolean): UpdateRelease? {
        _state.update { it.copy(checking = true, error = null, statusMessage = if (userInitiated) "Checking GitHub releases…" else it.statusMessage) }
        return try {
            val latest = fetchLatestRelease(BuildConfig.GITHUB_REPO)
            val now = System.currentTimeMillis()
            prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()

            val update = latest?.takeIf { AppVersion.isNewer(it.versionName, BuildConfig.VERSION_NAME) }
            if (update != null) {
                saveAvailable(update)
                _state.update { it.withAvailable(update, now) }
                if (notifyOnBackground) {
                    val lastNotified = prefs.getString(KEY_LAST_NOTIFIED_TAG, null)
                    if (lastNotified != update.tagName) {
                        notifyUpdateAvailable(update)
                        prefs.edit().putString(KEY_LAST_NOTIFIED_TAG, update.tagName).apply()
                    }
                }
                update
            } else {
                clearAvailable()
                _state.update {
                    it.copy(
                        checking = false,
                        lastCheckedMs = now,
                        available = null,
                        statusMessage = if (userInitiated) "You're on the latest beta (v${BuildConfig.VERSION_NAME})" else null,
                        error = null
                    )
                }
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            _state.update {
                it.copy(
                    checking = false,
                    statusMessage = if (userInitiated) null else it.statusMessage,
                    error = if (userInitiated) "Could not check for updates: ${e.message ?: "network error"}" else null
                )
            }
            null
        }
    }

    fun downloadAndInstall(activity: Activity) {
        val release = _state.value.available ?: return
        val apkUrl = release.apkUrl
        if (apkUrl.isNullOrBlank()) {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
            return
        }
        if (_state.value.downloadProgress != null) return

        scope.launch {
            _state.update { it.copy(downloadProgress = 0f, error = null, statusMessage = "Downloading ${release.versionName}…") }
            try {
                val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                // Clean old cached APKs so cache doesn't grow.
                updatesDir.listFiles()?.forEach { it.delete() }
                val fileName = (release.apkName ?: "drivebeam-${release.versionName}.apk")
                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val targetFile = File(updatesDir, fileName)

                downloadFile(apkUrl, targetFile, release.apkSizeBytes) { fraction ->
                    _state.update { it.copy(downloadProgress = fraction) }
                }

                _state.update {
                    it.copy(
                        downloadProgress = null,
                        downloadedApkPath = targetFile.absolutePath,
                        statusMessage = "Ready to install ${release.versionName}"
                    )
                }
                withContext(Dispatchers.Main) {
                    launchApkInstaller(appContext, targetFile) // the activity may be gone by now
                }
            } catch (e: Exception) {
                Log.w(TAG, "Update download failed", e)
                _state.update {
                    it.copy(
                        downloadProgress = null,
                        statusMessage = null,
                        error = "Download failed: ${e.message ?: "network error"}"
                    )
                }
            }
        }
    }

    fun installDownloadedIfReady(activity: Activity) {
        val path = _state.value.downloadedApkPath ?: return
        val file = File(path)
        if (file.exists()) launchApkInstaller(activity, file)
    }

    private fun launchApkInstaller(context: Context, apkFile: File) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.update {
                it.copy(statusMessage = "Allow installing apps from DriveBeam, then tap Install again.")
            }
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    private fun notifyUpdateAvailable(release: UpdateRelease) {
        if (Build.VERSION.SDK_INT >= 33 &&
            appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(NOTIFICATION_CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val openApp = PendingIntent.getActivity(
            appContext,
            101,
            Intent(appContext, PhoneActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val label = if (release.isBeta) "${release.versionName} (Beta)" else release.versionName
        val summary = release.notes.lineSequence().firstOrNull { it.isNotBlank() }?.take(140)
            ?: "Tap to view release notes and install the update."
        val notification = Notification.Builder(appContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(AppIcon.CAR.id(CarPreferences.get(appContext).settings.value.style, on = true))
            .setContentTitle("DriveBeam update: $label")
            .setContentText(summary)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private fun loadInitialState(): UpdateUiState {
        val lastChecked = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        val saved = loadSavedAvailable()?.takeIf { AppVersion.isNewer(it.versionName, BuildConfig.VERSION_NAME) }
        return UpdateUiState(
            currentVersion = BuildConfig.VERSION_NAME,
            isBeta = BuildConfig.IS_BETA,
            lastCheckedMs = lastChecked,
            available = saved,
            statusMessage = saved?.let { "New ${if (it.isBeta) "beta " else ""}version available: ${it.versionName}" }
        )
    }

    private fun saveAvailable(release: UpdateRelease) {
        prefs.edit()
            .putString(KEY_AVAIL_TAG, release.tagName)
            .putString(KEY_AVAIL_VERSION, release.versionName)
            .putString(KEY_AVAIL_TITLE, release.title)
            .putString(KEY_AVAIL_NOTES, release.notes)
            .putBoolean(KEY_AVAIL_BETA, release.isBeta)
            .putString(KEY_AVAIL_APK_URL, release.apkUrl)
            .putString(KEY_AVAIL_APK_NAME, release.apkName)
            .putLong(KEY_AVAIL_APK_SIZE, release.apkSizeBytes)
            .putString(KEY_AVAIL_HTML_URL, release.htmlUrl)
            .apply()
    }

    private fun clearAvailable() {
        prefs.edit()
            .remove(KEY_AVAIL_TAG)
            .remove(KEY_AVAIL_VERSION)
            .remove(KEY_AVAIL_TITLE)
            .remove(KEY_AVAIL_NOTES)
            .remove(KEY_AVAIL_BETA)
            .remove(KEY_AVAIL_APK_URL)
            .remove(KEY_AVAIL_APK_NAME)
            .remove(KEY_AVAIL_APK_SIZE)
            .remove(KEY_AVAIL_HTML_URL)
            .apply()
    }

    private fun loadSavedAvailable(): UpdateRelease? {
        val tag = prefs.getString(KEY_AVAIL_TAG, null) ?: return null
        val version = prefs.getString(KEY_AVAIL_VERSION, null) ?: return null
        val htmlUrl = prefs.getString(KEY_AVAIL_HTML_URL, null) ?: return null
        return UpdateRelease(
            tagName = tag,
            versionName = version,
            title = prefs.getString(KEY_AVAIL_TITLE, tag) ?: tag,
            notes = prefs.getString(KEY_AVAIL_NOTES, "") ?: "",
            isBeta = prefs.getBoolean(KEY_AVAIL_BETA, true),
            apkUrl = prefs.getString(KEY_AVAIL_APK_URL, null),
            apkName = prefs.getString(KEY_AVAIL_APK_NAME, null),
            apkSizeBytes = prefs.getLong(KEY_AVAIL_APK_SIZE, 0L),
            htmlUrl = htmlUrl
        )
    }

    companion object {
        private const val TAG = "AppUpdater"
        private const val WORK_NAME = "carplay_sender_update_check"
        private const val PREFS_NAME = "app_updates"
        private const val NOTIFICATION_CHANNEL_ID = "app_updates"
        private const val NOTIFICATION_ID = 2001
        private const val CHECK_INTERVAL_HOURS = 24L
        /** Turning the phone or coming back from a system page opens the app again, and GitHub allows 60 checks an hour. */
        private const val OPEN_AGAIN_MS = 60_000L

        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_LAST_NOTIFIED_TAG = "last_notified_tag"
        private const val KEY_AVAIL_TAG = "avail_tag"
        private const val KEY_AVAIL_VERSION = "avail_version"
        private const val KEY_AVAIL_TITLE = "avail_title"
        private const val KEY_AVAIL_NOTES = "avail_notes"
        private const val KEY_AVAIL_BETA = "avail_beta"
        private const val KEY_AVAIL_APK_URL = "avail_apk_url"
        private const val KEY_AVAIL_APK_NAME = "avail_apk_name"
        private const val KEY_AVAIL_APK_SIZE = "avail_apk_size"
        private const val KEY_AVAIL_HTML_URL = "avail_html_url"

        internal fun shouldCheckOnOpen(state: UpdateUiState, nowMs: Long): Boolean =
            !state.checking && state.downloadProgress == null && nowMs - state.lastCheckedMs !in 0 until OPEN_AGAIN_MS

        /** What is known about a version already, such as its download, stays; that of an older one does not. */
        internal fun UpdateUiState.withAvailable(update: UpdateRelease, nowMs: Long): UpdateUiState {
            val known = available?.tagName == update.tagName
            return copy(
                checking = false,
                lastCheckedMs = nowMs,
                available = update,
                downloadedApkPath = downloadedApkPath.takeIf { known },
                statusMessage = if (known && downloadedApkPath != null) statusMessage
                else "New ${if (update.isBeta) "beta " else ""}version available: ${update.versionName}",
                error = null
            )
        }

        /**
         * Queries GitHub Releases (`/releases?per_page=10`) so beta/prerelease builds are included
         * (unlike `/releases/latest`, which excludes prereleases), and picks the highest version.
         */
        internal fun fetchLatestRelease(repo: String): UpdateRelease? {
            val conn = (URL("https://api.github.com/repos/$repo/releases?per_page=10").openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "DriveBeam/${BuildConfig.VERSION_NAME}")
            }
            return try {
                val code = conn.responseCode
                if (code == 404) return null
                if (code !in 200..299) error("GitHub HTTP $code")
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                parseHighestRelease(body)
            } finally {
                conn.disconnect()
            }
        }

        internal fun parseHighestRelease(jsonBody: String): UpdateRelease? {
            val array = JSONArray(jsonBody)
            var best: Pair<AppVersion, UpdateRelease>? = null
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                if (obj.optBoolean("draft", false)) continue
                val release = parseReleaseObject(obj) ?: continue
                val parsed = AppVersion.parse(release.versionName) ?: continue
                if (best == null || parsed > best.first) {
                    best = parsed to release
                }
            }
            return best?.second
        }

        private fun parseReleaseObject(obj: JSONObject): UpdateRelease? {
            val tag = obj.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val version = tag.removePrefix("v").removePrefix("V")
            val isPrerelease = obj.optBoolean("prerelease", false) || version.contains("beta", ignoreCase = true)
            val htmlUrl = obj.optString("html_url").ifBlank { "https://github.com/${BuildConfig.GITHUB_REPO}/releases" }
            val assets = obj.optJSONArray("assets")
            var apkUrl: String? = null
            var apkName: String? = null
            var apkSize = 0L
            if (assets != null) {
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    val name = asset.optString("name")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                        apkName = name
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }
            return UpdateRelease(
                tagName = tag,
                versionName = version,
                title = obj.optString("name").ifBlank { tag },
                notes = obj.optString("body").trim(),
                isBeta = isPrerelease,
                apkUrl = apkUrl,
                apkName = apkName,
                apkSizeBytes = apkSize,
                htmlUrl = htmlUrl
            )
        }

        private fun downloadFile(url: String, destination: File, expectedSize: Long, onProgress: (Float) -> Unit) {
            var currentUrl = url
            var redirects = 0
            while (true) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "DriveBeam/${BuildConfig.VERSION_NAME}")
                }
                val code = try {
                    conn.responseCode
                } catch (e: java.io.IOException) {
                    conn.disconnect()
                    throw e
                }
                if (code in 301..308 && redirects < 5) {
                    val next = conn.getHeaderField("Location") ?: error("Redirect missing Location")
                    conn.disconnect()
                    currentUrl = next
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    error("HTTP $code")
                }
                val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize
                try {
                    conn.inputStream.use { input ->
                        FileOutputStream(destination).use { out ->
                            val buf = ByteArray(16 * 1024)
                            var copied = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                out.write(buf, 0, read)
                                copied += read
                                if (total > 0L) {
                                    onProgress((copied.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
                onProgress(1f)
                return
            }
        }
    }
}

class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val updater = (applicationContext as? dev.carplaysender.app.SenderApp)?.updater
            ?: AppUpdater(applicationContext)
        updater.checkForUpdates(userInitiated = false, notifyOnBackground = true)
        return Result.success()
    }
}
