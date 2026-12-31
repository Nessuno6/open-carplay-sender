package dev.carplaysender.launcher

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

internal data class NowPlaying(val title: String, val artist: String, val art: ImageBitmap?, val playing: Boolean)

/** Follows [controller]; null while nothing has been played. */
@Composable
internal fun rememberNowPlaying(controller: MediaController?): NowPlaying? {
    var now by remember(controller) { mutableStateOf(controller?.let(::snapshot)) }
    DisposableEffect(controller) {
        val callback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) { now = controller?.let(::snapshot) }
            override fun onPlaybackStateChanged(state: PlaybackState?) { now = controller?.let(::snapshot) }
            override fun onSessionDestroyed() { now = null }
        }
        controller?.registerCallback(callback)
        onDispose { controller?.unregisterCallback(callback) }
    }
    return now
}

private fun snapshot(controller: MediaController): NowPlaying? {
    val data = controller.metadata ?: return null
    val title = data.getString(MediaMetadata.METADATA_KEY_TITLE) ?: data.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: return null
    val art = data.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: data.getBitmap(MediaMetadata.METADATA_KEY_ART)
    return NowPlaying(
        title, data.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(), art?.asImageBitmap(),
        controller.playbackState?.state == PlaybackState.STATE_PLAYING
    )
}
