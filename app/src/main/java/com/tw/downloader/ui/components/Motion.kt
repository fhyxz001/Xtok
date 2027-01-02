package com.tw.downloader.ui.components

import android.animation.ValueAnimator
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

val AppEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * False when animations are removed in the system settings. Compose then jumps to final values on its own.
 * Ask only for decoration that has no meaningful final value, such as a loop or a burst.
 */
internal fun motionEnabled(): Boolean = ValueAnimator.areAnimatorsEnabled()

internal enum class Haptic { TICK, TAP, CONFIRM, LONG }

/** Goes through the view, so the system's touch feedback switch is always respected. */
internal fun View.haptic(kind: Haptic) {
    performHapticFeedback(when (kind) {
        Haptic.TICK -> HapticFeedbackConstants.CLOCK_TICK
        Haptic.TAP -> HapticFeedbackConstants.VIRTUAL_KEY
        Haptic.CONFIRM -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
        Haptic.LONG -> HapticFeedbackConstants.LONG_PRESS
    })
}

internal fun mix(from: Float, to: Float, at: Float) = from + (to - from) * at.coerceIn(0f, 1f)

/** Controls over video sink under the finger instead of showing a ripple. */
@Composable
internal fun InteractionSource.pressScale(): State<Float> {
    val pressed by collectIsPressedAsState()
    return animateFloatAsState(if (pressed) .86f else 1f, spring(dampingRatio = .55f, stiffness = 900f), label = "按压")
}

data class HeartBurst(
    val id: Long,
    val x: Float,
    val y: Float,
    val rotation: Float,
    val color: Color,
)

internal class HeartFrame(val scale: Float, val alpha: Float, val lift: Float)

/** Pops past its size, settles, rests long enough to be seen, then floats away while growing. */
internal fun heartFrame(t: Float): HeartFrame {
    val leaving = ((t - .55f) / .45f).coerceIn(0f, 1f)
    val scale = when {
        t < .14f -> mix(.35f, 1.22f, t / .14f)
        t < .24f -> mix(1.22f, .94f, (t - .14f) / .1f)
        t < .32f -> mix(.94f, 1f, (t - .24f) / .08f)
        else -> mix(1f, 1.5f, leaving)
    }
    return HeartFrame(scale, 1f - leaving, leaving * (2f - leaving))
}

private val burstSize = 220.dp
private val sparkPink = Color(0xFFFF8FA3)

/** Heart left behind by a double tap, or by each further tap of a streak. */
@Composable
fun HeartBurstItem(
    burst: HeartBurst,
    onFinished: (Long) -> Unit,
) {
    val progress = remember(burst.id) { Animatable(0f) }
    LaunchedEffect(burst.id) {
        if (motionEnabled()) {
            progress.animateTo(1f, tween(durationMillis = 880, easing = LinearEasing))
        } else {
            progress.snapTo(.4f)
            delay(450)
        }
        onFinished(burst.id)
    }
    Box(
        Modifier
            .offset {
                val half = burstSize.toPx() / 2f
                IntOffset((burst.x - half).roundToInt(), (burst.y - half).roundToInt())
            }
            .size(burstSize)
            .drawBehind { sparks((progress.value - .08f) / .5f, burst.rotation, burst.color, 46.dp.toPx(), 104.dp.toPx(), 4.5.dp.toPx()) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = AppIcons.Like,
            contentDescription = null,
            tint = burst.color,
            modifier = Modifier.size(104.dp).graphicsLayer {
                val frame = heartFrame(progress.value)
                scaleX = frame.scale
                scaleY = frame.scale
                alpha = frame.alpha
                translationY = -frame.lift * 72.dp.toPx()
                rotationZ = burst.rotation
            },
        )
    }
}

/** Eight dots flying outwards. [at] outside 0..1 draws nothing. */
private fun DrawScope.sparks(at: Float, turn: Float, color: Color, from: Float, to: Float, size: Float) {
    if (at <= 0f || at >= 1f) return
    val reach = mix(from, to, at * (2f - at))
    repeat(8) { index ->
        val angle = Math.toRadians(index * 45.0 + turn)
        // Alternate lengths so the burst does not read as a clock face.
        val distance = if (index % 2 == 0) reach else reach * .8f
        drawCircle(
            color = if (index % 2 == 0) color else sparkPink,
            radius = size * (1f - at),
            center = center + Offset((cos(angle) * distance).toFloat(), (sin(angle) * distance).toFloat()),
            alpha = 1f - at,
        )
    }
}

internal class LikePop {
    val scale = Animatable(1f)
    val ring = Animatable(1f)
}

/** Springs when [liked] turns on and dips when it turns off. Arriving at a liked video stays still. */
@Composable
internal fun rememberLikePop(key: Any, liked: Boolean): LikePop {
    val pop = remember(key) { LikePop() }
    var shown by remember(key) { mutableStateOf(liked) }
    LaunchedEffect(pop, liked) {
        if (shown == liked) return@LaunchedEffect
        shown = liked
        if (!motionEnabled()) return@LaunchedEffect
        if (liked) {
            launch {
                pop.ring.snapTo(0f)
                pop.ring.animateTo(1f, tween(460, easing = AppEaseOut))
            }
            pop.scale.snapTo(.45f)
            pop.scale.animateTo(1f, spring(dampingRatio = .36f, stiffness = 480f))
        } else {
            // A quick second tap cancels the burst above, do not leave half a ring behind.
            pop.ring.snapTo(1f)
            pop.scale.animateTo(.8f, tween(90))
            pop.scale.animateTo(1f, spring(dampingRatio = .6f, stiffness = 600f))
        }
    }
    return pop
}

internal fun Modifier.likeRing(pop: LikePop, color: Color): Modifier = drawBehind {
    val at = pop.ring.value
    if (at >= 1f) return@drawBehind
    val radius = mix(size.minDimension * .3f, size.minDimension * .78f, at)
    drawCircle(color, radius, style = Stroke(width = 5.dp.toPx() * (1f - at)), alpha = 1f - at)
    sparks(at, 22f, color, size.minDimension * .5f, size.minDimension * .98f, 2.6.dp.toPx())
}
