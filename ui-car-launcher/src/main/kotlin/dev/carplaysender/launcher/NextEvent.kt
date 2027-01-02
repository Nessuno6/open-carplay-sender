package dev.carplaysender.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Instances
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The next calendar event in the coming 12 hours, or null without one or without permission. */
internal suspend fun nextEvent(context: Context): String? = withContext(Dispatchers.IO) {
    if (context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return@withContext null
    val now = System.currentTimeMillis()
    val range = Instances.CONTENT_URI.buildUpon().let { ContentUris.appendId(it, now); ContentUris.appendId(it, now + 12 * 3_600_000L) }.build()
    runCatching { context.contentResolver.query(
        range, arrayOf(Instances.TITLE, Instances.BEGIN), "${Instances.ALL_DAY} = 0 AND ${Instances.BEGIN} >= ?", arrayOf("$now"), "${Instances.BEGIN} ASC"
    )?.use {
        if (it.moveToFirst()) "${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.getLong(1)))}  ${it.getString(0).orEmpty()}" else null
    } }.getOrNull() // the permission may go meanwhile, and some phones have no calendar
}
