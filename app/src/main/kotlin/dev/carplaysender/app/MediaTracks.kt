package dev.carplaysender.app

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.carplaysender.protocol.iap2.TrackInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** What [controller]'s app plays, for the car's own displays; null for nothing. */
internal fun tracks(context: Context, controller: MediaController): Flow<TrackInfo?> = callbackFlow {
    val app = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(controller.packageName, 0)).toString() }
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }
    // Kept, because asking for it again brings the whole album cover from the other app.
    var playing = controller.metadata
    val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            playing = metadata
            trySend(track(metadata, controller.playbackState, app))
        }
        override fun onPlaybackStateChanged(state: PlaybackState?) { trySend(track(playing, state, app)) }
        override fun onSessionDestroyed() { trySend(null) }
    }
    controller.registerCallback(callback, Handler(Looper.getMainLooper()))
    trySend(track(playing, controller.playbackState, app))
    awaitClose { controller.unregisterCallback(callback) }
}.distinctUntilChanged { old, new -> old == new || old != null && new != null && new.follows(old) }.conflate()

internal fun track(data: MediaMetadata?, state: PlaybackState?, app: String): TrackInfo? {
    fun text(vararg keys: String) = keys.firstNotNullOfOrNull { data?.getString(it)?.takeIf(String::isNotBlank) }
    val title = text(MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: return null
    val age = if (state == null || state.lastPositionUpdateTime <= 0) 0 else SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
    return TrackInfo(
        title = title,
        artist = text(MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE).orEmpty(),
        album = text(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
        durationMs = data!!.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
        playing = state?.state == PlaybackState.STATE_PLAYING,
        positionMs = state?.position?.coerceAtLeast(0) ?: 0,
        measuredAtNanos = System.nanoTime() - age * 1_000_000,
        speed = state?.playbackSpeed ?: 0f,
        appName = app
    )
}
