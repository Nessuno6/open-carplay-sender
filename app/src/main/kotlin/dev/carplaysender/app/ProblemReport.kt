package dev.carplaysender.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/** Helps the user file a bug on GitHub. Nothing is sent from here: the user attaches the log and submits. */
object ProblemReport {
    /** The new-issue page, with the fields of `.github/ISSUE_TEMPLATE/bug_report.yml` the app can fill in. */
    fun issueUrl(
        repo: String = BuildConfig.GITHUB_REPO,
        appVersion: String = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        phone: String = "${Build.MANUFACTURER} ${Build.MODEL}",
        android: String = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    ): Uri = Uri.parse("https://github.com/$repo/issues/new").buildUpon()
        .appendQueryParameter("template", "bug_report.yml")
        .appendQueryParameter("app_version", appVersion)
        .appendQueryParameter("phone", phone)
        .appendQueryParameter("android_version", android)
        .build()

    /** Copies [file] to the public Downloads folder, where a browser's file picker can find it. */
    fun saveToDownloads(context: Context, file: File) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Downloads is not available")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Downloads is not writable")
            output.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }
}
