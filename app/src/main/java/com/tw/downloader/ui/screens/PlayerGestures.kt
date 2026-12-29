package com.tw.downloader.ui.screens

import android.app.Activity
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.media3.common.Player
import com.tw.downloader.data.model.PlayerPrefs
import com.tw.downloader.utils.FormatUtils
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class DragAction { SEEK, BRIGHTNESS, VOLUME, PAGE, ZOOM, CHANNEL }

internal fun dragAction(xFraction: Float, dx: Float, dy: Float, prefs: PlayerPrefs, channels: Boolean = false): DragAction = when {
    channels -> if (abs(dx) > abs(dy)) DragAction.CHANNEL else DragAction.PAGE
    abs(dx) > abs(dy) -> if (prefs.seekGesture) DragAction.SEEK else DragAction.PAGE
    xFraction < .22f && prefs.brightnessGesture -> DragAction.BRIGHTNESS
    xFraction > .78f && prefs.volumeGesture -> DragAction.VOLUME
    else -> DragAction.PAGE
}

internal fun seekPosition(start: Long, duration: Long, fraction: Float, sensitivity: Float): Long =
    (start + (fraction * sensitivity * duration.coerceAtMost(120_000)).toLong()).coerceIn(0, duration.coerceAtLeast(0))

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

/** Decide once after touch slop. Never consume a middle vertical swipe or a tap intended for the pager. */
internal fun Modifier.playerGestures(
    active: Boolean, activity: Activity?, player: Player, prefs: PlayerPrefs, transform: VideoTransform,
    onChannel: ((Int) -> Unit)? = null, boosting: () -> Boolean,
): Modifier = pointerInput(active, player, prefs, transform, onChannel) {
    if (!active) return@pointerInput
    val audio = activity?.getSystemService(AudioManager::class.java)
    val stream = AudioManager.STREAM_MUSIC
    val window = activity?.window
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var action: DragAction? = null
        var horizontal = 0f
        var startPosition = 0L
        var target: Long? = null
        var initial = 0f
        var minVolume = 0
        var maxVolume = 0
        var lastVolume = -1
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = event.changes.count { it.pressed }
                if (fingers == 0) {
                    if (event.changes.none { it.isConsumed }) {
                        target?.let { player.seekTo(it) }
                        if (action == DragAction.CHANNEL && abs(horizontal) > size.width * .18f) {
                            onChannel?.invoke(if (horizontal < 0) 1 else -1)
                        }
                    }
                    break
                }
                if (boosting() || action == DragAction.PAGE) break
                if (fingers >= 2 && prefs.zoomGesture) {
                    action = DragAction.ZOOM
                    target = null
                }
                val delta = event.changes.first().position - down.position
                if (action == null) {
                    if (delta.getDistance() < viewConfiguration.touchSlop) continue
                    action = dragAction(down.position.x / size.width, delta.x, delta.y, prefs, channels = onChannel != null)
                    when (action) {
                        DragAction.CHANNEL -> Unit
                        DragAction.SEEK -> startPosition = player.currentPosition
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
                    DragAction.CHANNEL -> horizontal = delta.x
                    DragAction.ZOOM -> if (fingers >= 2) {
                        val center = event.calculateCentroid(useCurrent = false)
                        if (center != Offset.Unspecified) transform.pinch(event.calculateZoom(), event.calculatePan(), center, size.width, size.height)
                    }
                    DragAction.SEEK -> {
                        val duration = player.duration
                        if (duration <= 0 || !player.isCurrentMediaItemSeekable) {
                            transform.hint = "当前视频暂不支持拖动"
                            continue
                        }
                        val next = seekPosition(startPosition, duration, delta.x / size.width, prefs.sensitivity)
                        target = next
                        val diff = (next - startPosition) / 1000
                        transform.hint = "${if (diff >= 0) "快进" else "快退"} ${abs(diff)} 秒\n" +
                            "${FormatUtils.fmtDurationMs(next)} / ${FormatUtils.fmtDurationMs(duration)}"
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
        } finally {
            transform.hint = ""
        }
    }
}
