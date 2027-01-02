package com.tw.downloader.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown

import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.player.BarTouch
import com.tw.downloader.data.player.SeekBarState
import com.tw.downloader.data.player.barTouch
import com.tw.downloader.ui.theme.PureWhite
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Easy to hit without looking, although the line inside is only 2 dp thin. */
internal val seekBarTouch = 40.dp

/**
 * A hairline while watching that grows a handle as soon as it is touched. Positions are read only
 * while drawing, so a moving line does not recompose the controls around it.
 *
 * [lineBottom] is the distance from the line to the bottom of the touch area.
 */
@Composable
internal fun SeekBar(
    state: SeekBarState,
    paused: Boolean,
    loading: Boolean,
    onSeek: (Long) -> Unit,
    onRefused: () -> Unit,
    modifier: Modifier = Modifier,
    sidePadding: Dp = 12.dp,
    lineBottom: Dp = seekBarTouch / 2,
) {
    val view = LocalView.current
    val seek by rememberUpdatedState(onSeek)
    val refuse by rememberUpdatedState(onRefused)
    var pressed by remember(state) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var lag by remember(state) { mutableFloatStateOf(0f) }
    var gliding by remember(state) { mutableStateOf<Job?>(null) }
    // The line slides over to a distant finger. Only the drawing lags behind, the time shown is already exact.
    fun glide(from: Float) {
        gliding?.cancel()
        lag = from - state.fraction
        gliding = scope.launch { animate(lag, 0f, animationSpec = tween(190, easing = AppEaseOut)) { value, _ -> lag = value } }
    }
    val held = pressed || state.scrubbing
    val grow by animateFloatAsState(if (held) 1f else if (paused) .32f else 0f,
        spring(dampingRatio = .72f, stiffness = 700f), label = "进度条粗细")
    // Nothing can tell when a pulse is over once animations are removed, so show a steady line instead.
    val pulse = if (loading && !held && motionEnabled()) rememberInfiniteTransition(label = "缓冲").animateFloat(
        0f, 1f, infiniteRepeatable(tween(950, easing = FastOutSlowInEasing)), label = "缓冲线") else null
    val steady = loading && !held && pulse == null
    // Screen readers repeat every change of a focused bar; five-second steps keep them usable.
    val spokenMs by remember(state) { derivedStateOf {
        if (state.scrubbing) state.shownMs else state.shownMs / 5_000L * 5_000L
    } }
    val lengthMs = state.durationMs
    val enabled = state.enabled
    Box(modifier.fillMaxWidth().height(seekBarTouch)
        .systemGestureExclusion()
        .semantics {
            contentDescription = "播放进度"
            stateDescription = if (lengthMs > 0L) {
                "${FormatUtils.fmtDurationMs(spokenMs)}，共 ${FormatUtils.fmtDurationMs(lengthMs)}"
            } else "正在加载"
            progressBarRangeInfo = ProgressBarRangeInfo(
                if (lengthMs > 0L) (spokenMs.toFloat() / lengthMs).coerceIn(0f, 1f) else 0f, 0f..1f)
            if (enabled) setProgress { value ->
                val from = state.fraction
                state.jumpTo(value)?.let(seek)
                glide(from)
                true
            } else disabled()
        }
        .pointerInput(state) {
            // Keyed on the bar alone: learning the exact length must not interrupt a drag that is under way.
            val side = sidePadding.toPx()
            fun at(x: Float) = ((x - side) / (size.width - 2f * side).coerceAtLeast(1f)).coerceIn(0f, 1f)
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                pressed = state.enabled
                val from = state.fraction
                try {
                    // Decided here and not by a horizontal slop alone: that one reports a vertical swipe as a tap
                    // wherever no pager is around to claim it, as in landscape.
                    var touch = BarTouch.UNDECIDED
                    var last = down
                    while (touch == BarTouch.UNDECIDED) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        if (change == null || change.isConsumed) {
                            touch = BarTouch.LEAVE
                            break
                        }
                        last = change
                        val moved = change.position - down.position
                        touch = barTouch(moved.x, moved.y, viewConfiguration.touchSlop)
                        if (!change.pressed) {
                            if (touch != BarTouch.UNDECIDED) touch = BarTouch.LEAVE
                            break
                        }
                        // A parent that claims this very movement shows it only after its own turn.
                        if (touch == BarTouch.UNDECIDED && awaitPointerEvent(PointerEventPass.Final).changes
                                .any { it.id == down.id && it.isConsumed }) touch = BarTouch.LEAVE
                    }
                    when {
                        touch == BarTouch.LEAVE -> Unit
                        touch == BarTouch.UNDECIDED -> if (state.enabled) {
                            // Lifted without ever leaving the spot.
                            last.consume()
                            view.haptic(Haptic.TICK)
                            state.jumpTo(at(last.position.x))?.let(seek)
                            glide(from)
                        }
                        state.begin(at(last.position.x)) -> {
                            last.consume()
                            view.haptic(Haptic.TICK)
                            glide(from)
                            var edge = false
                            val lifted = horizontalDrag(down.id) { change ->
                                val to = at(change.position.x)
                                state.dragTo(to)
                                change.consume()
                                val atEdge = to == 0f || to == 1f
                                if (atEdge && !edge) view.haptic(Haptic.TICK)
                                edge = atEdge
                            }
                            val landing = if (lifted) state.release() else state.cancel()
                            landing?.let(seek)
                        }
                        else -> {
                            last.consume()
                            refuse()
                            horizontalDrag(down.id) { it.consume() }
                        }
                    }
                } finally {
                    pressed = false
                    // Only still dragging when the gesture was cut off, by a turned screen or a closing page.
                    state.abort()
                }
            }
        }
        .drawBehind {
            val side = sidePadding.toPx()
            val y = size.height - lineBottom.toPx()
            val thick = mix(2.dp.toPx(), 7.dp.toPx(), grow)
            val width = size.width - 2f * side
            val played = (state.fraction + lag).coerceIn(0f, 1f) * width
            line(side, width, y, thick, PureWhite.copy(mix(.22f, .34f, grow)))
            if (grow > .05f) line(side, state.bufferedFraction * width, y, thick, PureWhite.copy(.24f * grow))
            line(side, played, y, thick, PureWhite.copy(if (steady) .4f else mix(.62f, 1f, grow)))
            pulse?.value?.let { at ->
                val reach = width * mix(.06f, 1f, at)
                line(side + (width - reach) / 2f, reach, y, thick, PureWhite.copy(.9f * (1f - at)))
            }
            if (grow > .02f) {
                val center = Offset(side + played, y)
                drawCircle(Color.Black.copy(.22f * grow.coerceAtMost(1f)), 9.dp.toPx() * grow, center)
                drawCircle(PureWhite, 7.5.dp.toPx() * grow, center)
            }
        })
}

private fun DrawScope.line(left: Float, width: Float, centerY: Float, thick: Float, color: Color) {
    if (width <= 0f) return
    drawRoundRect(color, Offset(left, centerY - thick / 2f), Size(width, thick), CornerRadius(thick / 2f))
}

private val scrubShadow = Shadow(Color.Black.copy(.55f), blurRadius = 10f)

/** Large time shown while dragging, in digits of equal width so it does not shiver. */
@Composable
internal fun ScrubTime(state: SeekBarState, modifier: Modifier = Modifier) {
    AnimatedVisibility(state.scrubbing, modifier, enter = fadeIn(tween(120)) + scaleIn(tween(160), initialScale = .9f),
        exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = .96f)) {
        val seconds by remember(state) { derivedStateOf { state.shownMs / 1000L } }
        val style = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum", shadow = scrubShadow)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(FormatUtils.fmtDurationMs(seconds * 1000L), style = style, color = PureWhite, maxLines = 1)
            Text("  /  ", style = style, color = PureWhite.copy(.5f), maxLines = 1)
            Text(FormatUtils.fmtDurationMs(state.durationMs), style = style, color = PureWhite.copy(.62f), maxLines = 1)
        }
    }
}
