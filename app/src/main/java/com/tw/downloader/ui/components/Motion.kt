package com.tw.downloader.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

import kotlin.math.roundToInt

val AppEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

data class HeartBurst(
    val id: Long,
    val x: Float,
    val y: Float,
    val rotation: Float,
    val color: Color,
)

/**
 * Animated floating heart overlay spawned by double-tap gestures in the player.
 */
@Composable
fun HeartBurstItem(
    burst: HeartBurst,
    onFinished: (Long) -> Unit,
) {
    val progress = remember(burst.id) { Animatable(0f) }

    LaunchedEffect(burst.id) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 820, easing = AppEaseOut),
        )
        onFinished(burst.id)
    }

    val p = progress.value
    val scale = when {
        p < 0.18f -> 0.3f + (p / 0.18f) * 1.15f
        p < 0.35f -> 1.45f - ((p - 0.18f) / 0.17f) * 0.35f
        else -> 1.1f + (p - 0.35f) * 0.6f
    }
    val alpha = when {
        p < 0.45f -> 1f
        else -> (1f - (p - 0.45f) / 0.55f).coerceIn(0f, 1f)
    }
    val liftY = -p * 180f

    Icon(
        imageVector = Icons.Rounded.Favorite,
        contentDescription = null,
        tint = burst.color,
        modifier = Modifier
            .offset {
                IntOffset(
                    x = (burst.x - 52.dp.toPx()).roundToInt(),
                    y = (burst.y - 52.dp.toPx() + liftY).roundToInt(),
                )
            }
            .size(104.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
                rotationZ = burst.rotation
            },
    )
}
