package com.tw.downloader.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import java.io.File

val posterShape = RoundedCornerShape(8.dp)
val gridPadding = PaddingValues(start = pageGutter, end = pageGutter, top = 8.dp, bottom = 22.dp)
val gridGap = Arrangement.spacedBy(8.dp)
internal val videoGridPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 16.dp)
internal val videoGridGap = Arrangement.spacedBy(6.dp)
private const val coverRatio = .75f

@Composable
fun videoColumns(): GridCells = if (LocalConfiguration.current.screenWidthDp < 540) {
    GridCells.Fixed(2)
} else GridCells.Adaptive(166.dp)

@Composable
fun SectionTabs(labels: List<String>, active: Int, onChoose: (Int) -> Unit) {
    val spacing = if (labels.size <= 3) Arrangement.SpaceEvenly else Arrangement.Start
    TabStrip(labels, active, gutter = 6.dp, spacing = spacing) { index, chosen ->
        val line by animateDpAsState(if (chosen) 24.dp else 0.dp, label = "channel")
        Column(Modifier.selectable(chosen, role = Role.Tab) { onChoose(index) }.heightIn(min = 48.dp)
            .padding(horizontal = 11.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(labels[index], style = MaterialTheme.typography.titleMedium,
                fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                color = if (chosen) TextPrimary else TextTertiary, maxLines = 1)
            Spacer(Modifier.height(6.dp))
            Box(Modifier.width(line).height(3.dp).background(TextPrimary, CircleShape))
        }
    }
}

@Composable
internal fun FilterTabs(labels: List<String>, active: Int, onChoose: (Int) -> Unit) {
    TabStrip(labels, active, gutter = pageGutter, spacing = Arrangement.spacedBy(6.dp)) { index, chosen ->
        FilterChipPill(labels[index], chosen) { onChoose(index) }
    }
}

@Composable
private fun TabStrip(labels: List<String>, active: Int, gutter: Dp, spacing: Arrangement.Horizontal,
                     content: @Composable (Int, Boolean) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(active, labels) {
        if (active !in labels.indices) return@LaunchedEffect
        val layout = state.layoutInfo
        val item = layout.visibleItemsInfo.find { it.index == active }
        val contentEnd = layout.viewportEndOffset - layout.afterContentPadding
        if (item == null || item.offset < 0 || item.offset + item.size > contentEnd) {
            state.animateScrollToItem(active)
        }
    }
    LazyRow(Modifier.fillMaxWidth().selectableGroup(), state = state, contentPadding = PaddingValues(horizontal = gutter),
        horizontalArrangement = spacing) {
        items(labels.size) { index -> content(index, index == active) }
    }
}

@Composable
fun VideoPoster(poster: String, modifier: Modifier, version: Long = 0L) {
    Box(modifier.background(Surface), contentAlignment = Alignment.Center) {
        Icon(AppIcons.PlayOutline, null, tint = TextTertiary.copy(.45f), modifier = Modifier.size(36.dp))
        if (poster.isNotBlank()) {
            val context = LocalContext.current
            val request = remember(poster, version) {
                ImageRequest.Builder(context).data(if (poster.startsWith('/')) File(poster) else poster)
                    .apply { if (version != 0L) memoryCacheKey("$poster:$version").diskCacheKey("$poster:$version") }
                    .crossfade(160).build()
            }
            AsyncImage(request, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
    }
}

@Composable
fun LikeButton(liked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick, modifier) {
        Box(Modifier.size(32.dp).background(Color.Black.copy(.45f), CircleShape), Alignment.Center) {
            Icon(if (liked) AppIcons.Like else AppIcons.LikeOutline,
                if (liked) "取消喜欢" else "喜欢", tint = if (liked) Heart else PureWhite, modifier = Modifier.size(19.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoCard(
    video: VideoEntry,
    liked: Boolean,
    onLike: () -> Unit,
    onPlay: () -> Unit,
    subtitle: String = "",
    badge: String = "",
    selecting: Boolean = false,
    checked: Boolean = false,
    onSelect: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    coverVersion: Long = 0L,
    progress: Float = 0f,
    modifier: Modifier = Modifier,
) {
    val title = video.posterTitle()
    Column(Modifier.fillMaxWidth().then(modifier).clip(posterShape)
        .semantics { if (selecting) selected = checked }) {
        Box(Modifier.fillMaxWidth().aspectRatio(coverRatio).clip(posterShape)
            .clickable(role = Role.Button, onClickLabel = if (selecting) "切换选择" else "播放") {
                if (selecting && onSelect != null) onSelect() else onPlay()
            }
            .then(if (checked) Modifier.border(2.dp, Accent, posterShape) else Modifier)) {
            PosterPreview(video, version = coverVersion, enabled = !selecting)
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(62.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.76f)))))
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (video.pv != null) {
                    Icon(AppIcons.PlayOutline, null, tint = PureWhite, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(FormatUtils.fmtCount(video.pv), style = MaterialTheme.typography.labelMedium, color = PureWhite)
                }
                Spacer(Modifier.weight(1f))
                Text(FormatUtils.fmtDuration(video.durationSec), style = MaterialTheme.typography.labelMedium, color = PureWhite)
            }
            CoverProgress(progress, Modifier.align(Alignment.BottomCenter))
            if (selecting) {
                if (checked) Box(Modifier.matchParentSize().background(Accent.copy(.14f)))
                Icon(if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    null, tint = if (checked) Accent else PureWhite,
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).background(Color.Black.copy(.5f), CircleShape).size(26.dp))
            } else {
                if (badge.isNotEmpty()) Text(badge, style = MaterialTheme.typography.labelSmall, color = PureWhite,
                    modifier = Modifier.padding(start = 8.dp, top = 10.dp, end = 48.dp)
                        .background(Color.Black.copy(.62f), MaterialTheme.shapes.extraSmall)
                        .padding(horizontal = 6.dp, vertical = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                LikeButton(liked, onLike, Modifier.align(Alignment.TopEnd))
            }
        }
        Row(Modifier.fillMaxWidth().combinedClickable(
            onClickLabel = if (selecting) "切换选择" else "播放",
            onLongClickLabel = if (selecting) null else "多选", onLongClick = if (selecting) null else onSelect,
            onClick = if (selecting && onSelect != null) onSelect else onPlay,
        ), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 2.dp, top = 8.dp, bottom = 3.dp).heightIn(min = 60.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                else Spacer(Modifier.height(19.dp))
            }
            if (!selecting && onMore != null) IconButton(onMore, Modifier.size(48.dp)) {
                Icon(AppIcons.More, "更多操作", tint = TextSecondary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
internal fun CoverProgress(progress: Float, modifier: Modifier) {
    if (progress > 0f) LinearProgressIndicator(
        progress = { progress.coerceAtMost(1f) }, modifier = modifier.fillMaxWidth().height(2.dp),
        color = Cyan, trackColor = PureWhite.copy(.28f), gapSize = 0.dp, drawStopIndicator = {},
    )
}

@Composable
internal fun rememberSkeletonPulse(): Float {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = .32f, targetValue = .78f,
        animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "skeleton alpha",
    )
    return alpha
}

@Composable
fun GridLoading() {
    val pulse = rememberSkeletonPulse()
    LazyVerticalGrid(videoColumns(), contentPadding = videoGridPadding, verticalArrangement = gridGap,
        horizontalArrangement = videoGridGap, userScrollEnabled = false) {
        items(10) {
            Column(Modifier.graphicsLayer { alpha = pulse }) {
                Box(Modifier.fillMaxWidth().aspectRatio(coverRatio).background(SurfaceVariant, posterShape))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 2.dp, top = 8.dp, bottom = 3.dp).heightIn(min = 60.dp)) {
                        Box(Modifier.fillMaxWidth().height(20.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
                        Box(Modifier.fillMaxWidth().height(20.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
                        Spacer(Modifier.height(2.dp))
                        Box(Modifier.fillMaxWidth(.55f).height(17.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
                    }
                    Box(Modifier.size(48.dp).padding(14.dp).background(SurfaceVariant, CircleShape))
                }
            }
        }
    }
}

@Composable
fun PlaybackSkeleton(modifier: Modifier = Modifier) {
    val pulse = rememberSkeletonPulse()
    Box(modifier.fillMaxSize().background(PlayerBg)) {
        Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 72.dp, bottom = 42.dp)
            .graphicsLayer { alpha = pulse }) {
            Box(Modifier.width(96.dp).height(18.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(.86f).height(14.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth(.62f).height(14.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
            Spacer(Modifier.height(14.dp))
            Box(Modifier.width(120.dp).height(44.dp).background(SurfaceVariant, CircleShape))
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 48.dp).width(56.dp)
            .graphicsLayer { alpha = pulse }, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(6) { Box(Modifier.size(44.dp).background(SurfaceVariant, CircleShape)) }
        }
    }
}

@Composable
fun SearchResultSkeleton(modifier: Modifier = Modifier) {
    val pulse = rememberSkeletonPulse()
    LazyColumn(modifier.fillMaxSize(), contentPadding = gridPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(6) {
            Row(Modifier.fillMaxWidth().graphicsLayer { alpha = pulse }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(58.dp, 78.dp).background(SurfaceVariant, posterShape))
                Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.fillMaxWidth(.92f).height(16.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
                    Box(Modifier.fillMaxWidth(.68f).height(16.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
                    Box(Modifier.fillMaxWidth(.48f).height(12.dp).background(SurfaceVariant, RoundedCornerShape(4.dp)))
                }
            }
        }
    }
}
