package dev.carplaysender.launcher

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.Locale

internal data class NowPlaying(val title: String, val artist: String, val art: ImageBitmap?, val playing: Boolean, val progress: TrackProgress?)

/** Apps report the position only when something changes; in between it follows from the time since [reportedAtMs]. */
internal data class TrackProgress(val reportedMs: Long, val reportedAtMs: Long, val speed: Float, val durationMs: Long) {
    /** [nowMs] and [reportedAtMs] are in [SystemClock.elapsedRealtime]; a [speed] of 0 stands still. */
    fun positionAt(nowMs: Long): Long = (reportedMs + ((nowMs - reportedAtMs) * speed).toLong()).coerceIn(0, durationMs)
}

/** As music apps write it: 3:07, or 1:02:09 for long ones. */
internal fun trackTime(ms: Long): String {
    val seconds = ms / 1000
    val (h, m, s) = Triple(seconds / 3600, seconds / 60 % 60, seconds % 60)
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** Follows [controller]; null while nothing has been played. */
@Composable
internal fun rememberNowPlaying(controller: MediaController?): NowPlaying? {
    val player = remember(controller) { controller?.let(::Player) }
    var now by remember(controller) { mutableStateOf(player?.now()) }
    DisposableEffect(controller) {
        val callback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                player?.data = metadata
                now = player?.now()
            }
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                player?.state = state
                now = player?.now()
            }
            override fun onSessionDestroyed() { now = null }
        }
        controller?.registerCallback(callback)
        onDispose { controller?.unregisterCallback(callback) }
    }
    return now
}

/**
 * What a player said last. Players report often, mostly the same, and asking them again brings the whole
 * album cover each time.
 */
private class Player(controller: MediaController) {
    var data: MediaMetadata? = controller.metadata
    var state: PlaybackState? = controller.playbackState
    private val cover = Cover()

    fun now(): NowPlaying? = data?.let { nowPlaying(it, state, cover.picture(it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART))) }
}

/** The same picture for covers that look the same, so that the screen has nothing to draw again. */
internal class Cover {
    private var cover: Bitmap? = null
    private var picture: ImageBitmap? = null

    fun picture(next: Bitmap?): ImageBitmap? {
        if (next !== cover && !looksLike(next, cover)) {
            picture = next?.asImageBitmap()
            cover = next
        }
        return picture
    }

    /** A bitmap in the graphics memory would have to be fetched from there to compare it. */
    private fun looksLike(a: Bitmap?, b: Bitmap?) =
        a != null && b != null && a.config != Bitmap.Config.HARDWARE && b.config != Bitmap.Config.HARDWARE && a.sameAs(b)
}

private fun nowPlaying(data: MediaMetadata, state: PlaybackState?, art: ImageBitmap?): NowPlaying? {
    val title = data.getString(MediaMetadata.METADATA_KEY_TITLE) ?: data.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: return null
    return NowPlaying(
        title, data.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(), art,
        state?.state == PlaybackState.STATE_PLAYING,
        progress(data, state)
    )
}

/** Null where there is nothing to show, such as live radio. */
private fun progress(data: MediaMetadata, state: PlaybackState?): TrackProgress? {
    val duration = data.getLong(MediaMetadata.METADATA_KEY_DURATION)
    if (state == null || duration <= 0 || state.position < 0) return null
    val speed = if (state.state == PlaybackState.STATE_PLAYING) state.playbackSpeed else 0f
    return TrackProgress(state.position, state.lastPositionUpdateTime, speed, duration)
}
