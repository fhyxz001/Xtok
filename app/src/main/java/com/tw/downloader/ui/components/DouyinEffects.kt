package com.tw.downloader.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.tw.downloader.ui.theme.Accent
import com.tw.downloader.ui.theme.AccentCyan
import com.tw.downloader.ui.theme.AccentSoft
import com.tw.downloader.ui.theme.Background
import com.tw.downloader.ui.theme.Orange
import com.tw.downloader.ui.theme.PureWhite
import com.tw.downloader.ui.theme.Surface
import com.tw.downloader.ui.theme.SurfaceVariant
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

val DouyinEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Shared gradient brushes tuned for Douyin OLED dark UI.
 */
object DouyinGradients {
    val brand = Brush.linearGradient(listOf(Accent, AccentSoft))
    val brandVertical = Brush.verticalGradient(listOf(AccentSoft, Accent))
    val neon = Brush.linearGradient(listOf(AccentCyan, Accent))
    val neonHorizontal = Brush.horizontalGradient(listOf(AccentCyan, Color(0xFFFF3D6E), Accent))
    val warmRank1 = Brush.linearGradient(listOf(Accent, Orange))
    val warmRank2 = Brush.linearGradient(listOf(Orange, Color(0xFFFF9F1C)))
    val warmRank3 = Brush.linearGradient(listOf(Color(0xFFFFCA3A), Color(0xFFFF9F1C)))
    val progress = Brush.horizontalGradient(listOf(Accent, AccentSoft, AccentCyan))
    val topBarFade = Brush.verticalGradient(
        0f to Background.copy(alpha = 0.96f),
        0.72f to Background.copy(alpha = 0.88f),
        1f to Background.copy(alpha = 0f),
    )
    val bottomBarFade = Brush.verticalGradient(
        0f to Color.Transparent,
        0.3f to Background.copy(alpha = 0.82f),
        0.65f to Background.copy(alpha = 0.96f),
        1f to Background,
    )
    val cardBottomScrim = Brush.verticalGradient(
        0f to Color.Transparent,
        0.45f to Color.Black.copy(alpha = 0.28f),
        1f to Color.Black.copy(alpha = 0.82f),
    )
    val playerTopScrim = Brush.verticalGradient(
        0f to Color.Black.copy(alpha = 0.60f),
        0.55f to Color.Black.copy(alpha = 0.18f),
        1f to Color.Transparent,
    )
    val playerBottomScrim = Brush.verticalGradient(
        0f to Color.Transparent,
        0.38f to Color.Black.copy(alpha = 0.28f),
        0.72f to Color.Black.copy(alpha = 0.68f),
        1f to Color.Black.copy(alpha = 0.90f),
    )
    val avatarRing = Brush.sweepGradient(
        listOf(AccentCyan, Accent, AccentSoft, AccentCyan),
    )
    val subtleAmbient = Brush.verticalGradient(
        listOf(
            Color(0x18FE2C55),
            Color(0x0A25F4EE),
            Color.Transparent,
        ),
    )
}

/**
 * Spring bounce press animation attached to any InteractionSource.
 */
fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    targetScale: Float = 0.93f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) targetScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pressScale",
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Smooth clickable modifier with bouncy Douyin scale feedback and optional ripple suppression.
 */
fun Modifier.bounceClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.93f,
    onClick: () -> Unit,
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "bounceClickScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = onClick,
        )
}

/**
 * Diagonal shimmering gradient background for skeleton loading cards.
 */
fun Modifier.shimmerBackground(): Modifier = composed {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val translate by transition.animateFloat(
        initialValue = -320f,
        targetValue = 980f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmerTranslate",
    )
    val brush = Brush.linearGradient(
        colors = listOf(
            Surface,
            SurfaceVariant.copy(alpha = 0.95f),
            Color(0xFF2E2E42),
            SurfaceVariant.copy(alpha = 0.95f),
            Surface,
        ),
        start = Offset(translate, translate * 0.45f),
        end = Offset(translate + 320f, translate * 0.45f + 220f),
    )
    this.background(brush)
}

/**
 * Iconic Douyin dual-dot orbiting loader (cyan & brand-red crossing horizontally with depth scale).
 */
@Composable
fun DouyinLoadingDots(
    modifier: Modifier = Modifier,
    dotSize: Dp = 9.dp,
    spread: Dp = 11.dp,
) {
    val transition = rememberInfiniteTransition(label = "douyinLoader")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 780, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "douyinLoaderPhase",
    )

    Canvas(modifier = modifier.size(width = spread * 2 + dotSize + 8.dp, height = dotSize + 10.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = dotSize.toPx() / 2f
        val amp = spread.toPx()

        val xCyan = cx + sin(phase) * amp
        val sCyan = 0.78f + 0.30f * ((cos(phase) + 1f) / 2f)

        val xRed = cx + sin(phase + PI.toFloat()) * amp
        val sRed = 0.78f + 0.30f * ((cos(phase + PI.toFloat()) + 1f) / 2f)

        val drawCyanFirst = sCyan < sRed
        if (drawCyanFirst) {
            drawCircle(AccentCyan, radius = r * sCyan, center = Offset(xCyan, cy))
            drawCircle(Accent, radius = r * sRed, center = Offset(xRed, cy))
            drawCircle(
                color = Color(0xFF0A0A0F),
                radius = r * (sCyan.coerceAtMost(sRed) * 0.92f),
                center = Offset((xCyan + xRed) / 2f, cy),
                alpha = (1f - kotlin.math.abs(xCyan - xRed) / (amp * 2f)).coerceIn(0f, 1f) * 0.55f,
            )
        } else {
            drawCircle(Accent, radius = r * sRed, center = Offset(xRed, cy))
            drawCircle(AccentCyan, radius = r * sCyan, center = Offset(xCyan, cy))
            drawCircle(
                color = Color(0xFF0A0A0F),
                radius = r * (sCyan.coerceAtMost(sRed) * 0.92f),
                center = Offset((xCyan + xRed) / 2f, cy),
                alpha = (1f - kotlin.math.abs(xCyan - xRed) / (amp * 2f)).coerceIn(0f, 1f) * 0.55f,
            )
        }
    }
}

/**
 * Staggered 2-column skeleton loader for the Discover feed.
 */
@Composable
fun DouyinSkeletonGrid(
    modifier: Modifier = Modifier,
) {
    val leftHeights = listOf(228.dp, 180.dp, 240.dp)
    val rightHeights = listOf(188.dp, 242.dp, 196.dp)
    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            leftHeights.forEach { h -> SkeletonCard(h) }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            rightHeights.forEach { h -> SkeletonCard(h) }
        }
    }
}

@Composable
private fun SkeletonCard(imageHeight: Dp) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(imageHeight)
                .clip(RoundedCornerShape(12.dp))
                .shimmerBackground(),
        )
        Spacer(Modifier.height(7.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .height(11.dp)
                .clip(RoundedCornerShape(5.dp))
                .shimmerBackground(),
        )
        Spacer(Modifier.height(5.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .shimmerBackground(),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.48f)
                    .height(9.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .shimmerBackground(),
            )
        }
    }
}

/**
 * Compact gradient-ringed avatar displaying the author's initial.
 */
@Composable
fun DouyinInitialAvatar(
    name: String,
    size: Dp = 18.dp,
    showRing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val initial = name.trim().removePrefix("@").firstOrNull()?.uppercaseChar()?.toString() ?: "X"
    val bgBrush = remember(name) {
        val seed = name.hashCode() and 0x7FFFFFFF
        when (seed % 4) {
            0 -> Brush.linearGradient(listOf(Color(0xFFFE2C55), Color(0xFFFF6F61)))
            1 -> Brush.linearGradient(listOf(Color(0xFF25F4EE), Color(0xFF1A8FE3)))
            2 -> Brush.linearGradient(listOf(Color(0xFF8E2DE2), Color(0xFFFE2C55)))
            else -> Brush.linearGradient(listOf(Color(0xFFFF7A18), Color(0xFFFE2C55)))
        }
    }
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (showRing) {
                    Modifier.border(1.5.dp, DouyinGradients.avatarRing, CircleShape)
                        .padding(2.dp)
                } else Modifier,
            )
            .clip(CircleShape)
            .background(bgBrush),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = PureWhite,
            fontSize = (size.value * 0.46f).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/**
 * Sleek pill button with Douyin gradient background and spring press feedback.
 */
@Composable
fun DouyinGradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    brush: Brush = DouyinGradients.brand,
    shape: Shape = RoundedCornerShape(50),
    height: Dp = 44.dp,
) {
    Box(
        modifier = modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(brush)
            .bounceClickable(enabled = enabled, pressedScale = 0.96f, onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = PureWhite,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * Signature Douyin spinning vinyl record disc with drifting musical notes when playing.
 */
@Composable
fun DouyinVinylDisc(
    label: String,
    coverModel: Any?,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val discAngle = remember { Animatable(0f) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            while (true) {
                discAngle.animateTo(
                    targetValue = discAngle.value + 360f,
                    animationSpec = tween(durationMillis = 5200, easing = LinearEasing),
                )
            }
        } else {
            discAngle.stop()
        }
    }
    val infiniteTransition = rememberInfiniteTransition(label = "vinyl")
    val noteProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "vinylNote",
    )

    Box(modifier = modifier.size(size + 10.dp), contentAlignment = Alignment.Center) {
        // Subtle floating musical notes drifting upward while playing
        if (isPlaying) {
            val n1 = noteProgress
            val n2 = (noteProgress + 0.5f) % 1f
            listOf(n1 to AccentCyan, n2 to AccentSoft).forEach { (t, color) ->
                val driftX = (-14f - t * 14f + sin(t * 2f * PI.toFloat()) * 4f)
                val driftY = (-4f - t * 30f)
                val alpha = sin(t * PI.toFloat()).coerceIn(0f, 1f) * 0.85f
                Icon(
                    painter = painterResource(R.drawable.ic_dy_music_note),
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier
                        .size((11f + t * 4f).dp)
                        .graphicsLayer {
                            translationX = driftX
                            translationY = driftY
                            this.alpha = alpha
                            rotationZ = -18f + t * 36f
                        },
                )
            }
        }

        // Rotating disc body
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    rotationZ = discAngle.value % 360f
                }
                .clip(CircleShape)
                .background(
                    Brush.sweepGradient(
                        listOf(
                            Color(0xFF141418),
                            Color(0xFF33333F),
                            Color(0xFF111115),
                            Color(0xFF2B2B36),
                            Color(0xFF141418),
                        ),
                    ),
                )
                .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            // Grooves ring
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = this.size.minDimension / 2f
                drawCircle(
                    color = Color.White.copy(alpha = 0.08f),
                    radius = r * 0.82f,
                    style = Stroke(width = 1.dp.toPx()),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.06f),
                    radius = r * 0.68f,
                    style = Stroke(width = 0.8.dp.toPx()),
                )
            }

            // Inner cover art / avatar
            Box(
                modifier = Modifier
                    .size(size * 0.56f)
                    .clip(CircleShape)
                    .border(1.2.dp, DouyinGradients.neon, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (coverModel != null) {
                    AsyncImage(
                        model = coverModel,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    DouyinInitialAvatar(name = label, size = size * 0.56f)
                }
            }
        }
    }
}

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
fun DouyinHeartBurstItem(
    burst: HeartBurst,
    onFinished: (Long) -> Unit,
) {
    val progress = remember(burst.id) { Animatable(0f) }

    LaunchedEffect(burst.id) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 820, easing = DouyinEaseOut),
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
        painter = painterResource(R.drawable.ic_dy_heart_filled),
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
