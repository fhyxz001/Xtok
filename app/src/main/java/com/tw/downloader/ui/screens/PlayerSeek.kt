package com.tw.downloader.ui.screens

import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.tw.downloader.data.player.PlaybackLoad
import com.tw.downloader.data.player.PlaybackOrigin
import com.tw.downloader.data.player.ScrubFrames
import com.tw.downloader.data.player.SeekBarState
import com.tw.downloader.data.player.SeekSample
import com.tw.downloader.data.player.scrubFrames
import kotlinx.coroutines.delay

/** Every drop is exact. Preview frames use the nearest keyframe, and that setting must not leak into it. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun ExoPlayer.landAt(positionMs: Long) {
    setSeekParameters(SeekParameters.EXACT)
    seekTo(positionMs)
}

internal fun SeekBarState.refusal(): String =
    if (blocked) "这个视频不支持拖动进度" else "视频还在加载，请稍候"

/**
 * Keeps [state] in step with the player. The item is matched by the media ID of this very load:
 * tags built from metadata can change while the same video keeps playing.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun BindSeekBar(state: SeekBarState, player: ExoPlayer, load: PlaybackLoad?, active: Boolean,
                         origin: PlaybackOrigin?, cached: Boolean, privateMode: Boolean = false) {
    val context = LocalContext.current
    fun sync() {
        if (load == null || player.currentMediaItem?.mediaId != load.mediaId) {
            state.sync(null)
            return
        }
        val duration = player.duration.coerceAtLeast(0L)
        val playback = player.playbackState
        state.sync(SeekSample(
            positionMs = player.currentPosition,
            durationMs = duration,
            bufferedMs = player.bufferedPosition,
            seekable = player.isCurrentMediaItemSeekable,
            ready = duration > 0L || playback == Player.STATE_READY || playback == Player.STATE_ENDED,
            buffering = playback == Player.STATE_BUFFERING,
        ))?.let(player::landAt)
    }
    DisposableEffect(state, player, load) {
        // The same video from another source: nothing of it has been loaded yet.
        state.reopen()
        val listener = object : Player.Listener {
            // React to a ready clip or a finished seek at once, not on the next reading.
            override fun onEvents(source: Player, events: Player.Events) = sync()
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    LaunchedEffect(state, player, load, active) {
        while (active) {
            sync()
            delay(state.sampleIntervalMs)
        }
    }
    val scrubbing = state.scrubbing
    LaunchedEffect(state, player, load, active, scrubbing, origin, cached, privateMode) {
        if (!active || !scrubbing || privateMode) return@LaunchedEffect
        // The network may have changed since this item was opened. Check at the start of each drag.
        val unmetered = (origin == PlaybackOrigin.NAS_FILE || origin == PlaybackOrigin.NAS_COPY) &&
            context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false
        val frames = scrubFrames(origin, cached, unmetered, privateMode)
        if (frames == ScrubFrames.NONE) return@LaunchedEffect
        // The keyframe after the wanted one may lie beyond what is stored, the one before it never does.
        val nearest = if (frames == ScrubFrames.CACHED) SeekParameters.PREVIOUS_SYNC else SeekParameters.CLOSEST_SYNC
        try {
            while (true) {
                val idle = player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED
                state.nextPreview(idle, frames)?.let { position ->
                    player.setSeekParameters(nearest)
                    player.seekTo(position)
                }
                delay(40)
            }
        } finally {
            // However the drag ended, later seeks such as bookmarks must be exact again.
            player.setSeekParameters(SeekParameters.EXACT)
        }
    }
}
