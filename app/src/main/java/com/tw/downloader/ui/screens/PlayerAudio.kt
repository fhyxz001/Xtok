package com.tw.downloader.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay

private const val FOCUS_GRACE_MS = 30_000L

/** Muted playback leaves other apps alone, and a player nobody sees has no claim on the speaker either. */
internal fun mayHoldFocus(muted: Boolean, visible: Boolean, playing: Boolean, pausedMs: Long): Boolean =
    !muted && visible && (playing || pausedMs < FOCUS_GRACE_MS)

/**
 * Media3 keeps audio focus through a pause for as long as a video is loaded. Switching its handling off gives the
 * focus back and keeps the buffer; switching it on asks again, at once if the player is meant to play.
 */
internal fun ExoPlayer.holdFocus(hold: Boolean) = setAudioAttributes(AudioAttributes.DEFAULT, hold)

/** Place this before the effect that starts playback: focus has to be managed by then. */
@Composable
internal fun HoldAudioFocus(player: ExoPlayer, muted: Boolean, visible: Boolean, playing: Boolean) {
    LaunchedEffect(player, muted, visible, playing) {
        if (!playing && mayHoldFocus(muted, visible, playing = false, pausedMs = 0L)) delay(FOCUS_GRACE_MS)
        player.holdFocus(mayHoldFocus(muted, visible, playing, if (playing) 0L else FOCUS_GRACE_MS))
    }
}
