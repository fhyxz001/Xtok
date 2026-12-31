package com.tw.downloader.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.PlaybackLoad
import com.tw.downloader.data.player.PlaybackPhase
import kotlinx.coroutines.delay
import java.io.File

internal fun VideoEntry.posterTitle(): String = title.ifBlank {
    tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "视频 $id"
}

@OptIn(ExperimentalSharedTransitionApi::class)
internal class DiscoveryCoverScope(
    val shared: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
    val selectedKey: String?,
    val selectedPoster: String?,
    val fromGrid: Boolean = false,
)

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalDiscoveryCover = compositionLocalOf<DiscoveryCoverScope?> { null }

/** An opaque poster (or title placeholder) sits above the TextureView until the first frame. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun PlaybackPoster(
    poster: String,
    title: String,
    modifier: Modifier,
    visible: Boolean = true,
    contentScale: ContentScale = ContentScale.Crop,
    version: Long = 0L,
    discoveryKey: String? = null,
) {
    val transition = LocalDiscoveryCover.current?.takeIf {
        discoveryKey != null && it.selectedKey == discoveryKey && !it.selectedPoster.isNullOrBlank()
    }
    val model = transition?.selectedPoster ?: poster
    var inViewport by remember(discoveryKey) { mutableStateOf(false) }
    val trackViewport = LocalDiscoveryCover.current?.fromGrid == true && discoveryKey != null
    val viewportModifier = if (trackViewport) Modifier.onGloballyPositioned {
        inViewport = !it.boundsInWindow().isEmpty
    } else Modifier
    var sharing = false
    val sharedModifier = if (transition != null && (!transition.fromGrid || inViewport)) with(transition.shared) {
        val state = rememberSharedContentState("discovery-cover:$discoveryKey")
        sharing = state.isMatchFound && isTransitionActive
        Modifier.sharedElement(state, transition.visibility,
            boundsTransform = BoundsTransform { _, _ -> tween(280, easing = AppEaseOut) })
    } else Modifier
    val opacity by animateFloatAsState(if (visible || sharing) 1f else 0f, tween(if (visible || sharing) 0 else 160), label = "首帧封面")
    if (!visible && opacity == 0f && transition == null) return

    val context = LocalContext.current
    var loaded by remember(model, version) { mutableStateOf(false) }
    Box(modifier.then(viewportModifier).then(sharedModifier).graphicsLayer { alpha = if (sharing) 1f else opacity }
        .background(Color(0xFF141820)), contentAlignment = Alignment.Center) {
        if (!loaded) Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.SmartDisplay, null, tint = Color.White.copy(alpha = .46f), modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(6.dp))
            Text(title, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = .78f),
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
        if (model.isNotBlank()) {
            val request = remember(context, model, version) {
                ImageRequest.Builder(context).data(if (model.startsWith('/')) File(model) else model)
                    .apply { if (version != 0L) memoryCacheKey("$model:$version").diskCacheKey("$model:$version") }
                    .build()
            }
            AsyncImage(request, null, contentScale = if (sharing) ContentScale.Crop else contentScale,
                modifier = Modifier.matchParentSize(), onSuccess = { loaded = true }, onError = { loaded = false })
        }
    }
}

internal enum class PlaybackWait { NONE, STARTING, STARTUP_SLOW, BUFFERING, BUFFERING_SLOW }

@Composable
internal fun rememberPlaybackWait(load: PlaybackLoad?, enabled: Boolean): PlaybackWait {
    val phase = load?.phase
    // Resolving -> preparing is one startup wait. Media3 BUFFERING/READY churn before a frame
    // must not reset this timer. Subsequent buffering has its own timer and never hides the frame.
    val startup = enabled && phase in listOf(PlaybackPhase.RESOLVING, PlaybackPhase.FIRST_FRAME)
    val rebuffering = enabled && phase == PlaybackPhase.REBUFFERING
    var wait by remember(load, startup, rebuffering) { mutableStateOf(PlaybackWait.NONE) }
    LaunchedEffect(load, startup, rebuffering) {
        when {
            startup -> {
                delay(500)
                wait = PlaybackWait.STARTING
                delay(7_500)
                wait = PlaybackWait.STARTUP_SLOW
            }
            rebuffering -> {
                delay(350)
                wait = PlaybackWait.BUFFERING
                delay(7_650)
                wait = PlaybackWait.BUFFERING_SLOW
            }
        }
    }
    return wait
}
