package com.tw.downloader.ui.screens

import android.app.Activity
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.tw.downloader.data.model.PlayerPrefs
import com.tw.downloader.data.player.SeekBarState
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class DragAction { SEEK, BRIGHTNESS, VOLUME, PAGE, ZOOM, IGNORE }

internal fun dragAction(xFraction: Float, dx: Float, dy: Float, prefs: PlayerPrefs, homeFeed: Boolean = false): DragAction = when {
    abs(dx) > abs(dy) -> DragAction.SEEK
    homeFeed -> DragAction.PAGE
    xFraction < .22f -> DragAction.BRIGHTNESS
    xFraction > .78f -> DragAction.VOLUME
    else -> DragAction.PAGE
}

internal fun seekPosition(start: Long, duration: Long, fraction: Float, sensitivity: Float): Long =
    (start + (fraction * sensitivity * duration.coerceAtMost(120_000)).toLong()).coerceIn(0, duration.coerceAtLeast(0))

/**
 * One page per swipe. A spring carries on at the speed of the finger, and its coarse threshold ends it
 * early: the next video only starts once the page has come to rest.
 */
@Composable
internal fun pageFling(pager: PagerState) = PagerDefaults.flingBehavior(
    state = pager, pagerSnapDistance = PagerSnapDistance.atMost(1),
    snapAnimationSpec = spring(Spring.DampingRatioNoBouncy, 1_100f, 2f), snapPositionalThreshold = .18f)

@Stable
internal class VideoTransform {
    var zoom by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var hint by mutableStateOf("")

    fun pinch(factor: Float, pan: Offset, center: Offset, width: Int, height: Int) {
        val next = (zoom * factor).coerceIn(1f, 4f)
        val point = center - Offset(width / 2f, height / 2f)
        val moved = (offset - point) * (next / zoom) + point + pan
        val x = width * (next - 1) / 2
        val y = height * (next - 1) / 2
        offset = if (next == 1f) Offset.Zero else Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
        zoom = next
        hint = "画面 ${(next * 100).roundToInt()}%"
    }
}

/**
 * Tells a streak of likes from pausing. After a double tap, every further tap in quick succession adds
 * another heart right away, and none of them may pause the video.
 */
internal class TapStreak(private val now: () -> Long, private val windowMs: Long = 450L) {
    private var lastAt: Long? = null
    private var counted = false

    /** A finger went down. True when it continues a streak and deserves a heart now. */
    fun press(): Boolean {
        val last = lastAt
        counted = last != null && now() - last <= windowMs
        if (counted) lastAt = now()
        return counted
    }

    /** True when this double tap starts a streak, false when [press] already answered its second tap. */
    fun doubleTap(): Boolean {
        if (counted) return false
        lastAt = now()
        return true
    }

    /** True for a tap on its own, which plays or pauses. */
    fun tap(): Boolean = !counted
}

/**
 * Decide once after touch slop. Never consume a vertical page swipe or a tap.
 * With [pageOnly] every vertical swipe turns the page; otherwise the edges set brightness and volume.
 */
internal fun Modifier.playerGestures(
    active: Boolean, activity: Activity?, seek: SeekBarState, prefs: PlayerPrefs, transform: VideoTransform,
    pageOnly: Boolean, boosting: () -> Boolean, onSeek: (Long) -> Unit,
): Modifier = pointerInput(active, seek, prefs, transform, pageOnly) {
    if (!active) return@pointerInput
    val audio = activity?.getSystemService(AudioManager::class.java)
    val stream = AudioManager.STREAM_MUSIC
    val window = activity?.window
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var action: DragAction? = null
        var startPosition = 0L
        var initial = 0f
        var minVolume = 0
        var maxVolume = 0
        var lastVolume = -1
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                if (fingers == 0) {
                    if (action == DragAction.SEEK && event.changes.none { it.isConsumed }) seek.release()?.let(onSeek)
                    break
                }
                if (boosting() || action == DragAction.PAGE) break
                if (fingers >= 2) {
                    if (action == DragAction.SEEK) seek.cancel()?.let(onSeek)
                    action = DragAction.ZOOM
                }
                // A second finger may be listed first, and its position has nothing to do with this drag.
                val delta = (event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()).position - down.position
                if (action == null) {
                    if (delta.getDistance() < viewConfiguration.touchSlop) continue
                    action = dragAction(down.position.x / size.width, delta.x, delta.y, prefs, pageOnly)
                    when (action) {
                        DragAction.IGNORE -> Unit // Consume the drag so it cannot trigger a tap on release.
                        DragAction.SEEK -> {
                            startPosition = seek.shownMs
                            if (!seek.begin()) transform.hint = seek.refusal()
                        }
                        DragAction.BRIGHTNESS -> {
                            if (window == null) break
                            initial = window.attributes.screenBrightness.takeIf { it >= 0 } ?:
                                (Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
                        }
                        DragAction.VOLUME -> {
                            if (audio == null || audio.isVolumeFixed) break
                            minVolume = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(stream) else 0
                            maxVolume = audio.getStreamMaxVolume(stream)
                            lastVolume = audio.getStreamVolume(stream)
                            initial = (lastVolume - minVolume).toFloat() / (maxVolume - minVolume).coerceAtLeast(1)
                        }
                        else -> break
                    }
                }
                event.changes.forEach { it.consume() }
                val level = (initial - delta.y * prefs.sensitivity / (size.height * .75f)).coerceIn(0f, 1f)
                when (action) {
                    DragAction.ZOOM -> if (fingers >= 2) {
                        val center = event.calculateCentroid(useCurrent = false)
                        if (center != Offset.Unspecified) transform.pinch(event.calculateZoom(), event.calculatePan(), center, size.width, size.height)
                    }
                    // The progress bar follows along and shows the time, exactly as if it were dragged itself.
                    DragAction.SEEK -> if (seek.scrubbing) {
                        val duration = seek.durationMs
                        val next = seekPosition(startPosition, duration, delta.x / size.width, prefs.sensitivity)
                        seek.dragTo(next.toFloat() / duration.coerceAtLeast(1L))
                    }
                    DragAction.BRIGHTNESS -> {
                        val light = level.coerceAtLeast(.02f)
                        if (window != null) window.attributes = window.attributes.apply { screenBrightness = light }
                        transform.hint = "亮度 ${(light * 100).roundToInt()}%"
                    }
                    DragAction.VOLUME -> {
                        val volume = minVolume + (level * (maxVolume - minVolume)).roundToInt()
                        if (lastVolume != volume) {
                            try {
                                audio?.setStreamVolume(stream, volume, 0)
                                lastVolume = volume
                            } catch (_: SecurityException) {
                                transform.hint = "系统限制了音量调节"
                                continue
                            }
                        }
                        transform.hint = "音量 ${(level * 100).roundToInt()}%" + if (prefs.muted) " · 播放器静音" else ""
                    }
                    else -> Unit
                }
            }
            // Lifted after something else took the gesture over: go back to where the drag began.
            if (action == DragAction.SEEK) seek.cancel()?.let(onSeek)
        } finally {
            transform.hint = ""
            // Only still dragging when this page went away. The player may already hold another video.
            if (action == DragAction.SEEK) seek.cancel()
        }
    }
}
