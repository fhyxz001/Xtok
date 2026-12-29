package com.tw.downloader.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import java.io.File

val posterShape = RoundedCornerShape(8.dp)
val gridPadding = PaddingValues(start = pageGutter, end = pageGutter, top = 8.dp, bottom = 22.dp)
val gridGap = Arrangement.spacedBy(8.dp)

@Composable
fun videoColumns(): GridCells = if (LocalConfiguration.current.screenWidthDp < 540) {
    GridCells.Fixed(2)
} else GridCells.Adaptive(166.dp)

@Composable
fun SectionTabs(labels: List<String>, active: Int, onChoose: (Int) -> Unit) {
    val state = rememberLazyListState()
    LaunchedEffect(active) {
        val layout = state.layoutInfo
        val item = layout.visibleItemsInfo.find { it.index == active }
        if (item == null || item.offset < 0 || item.offset + item.size > layout.viewportEndOffset) {
            state.animateScrollToItem(active)
        }
    }
    LazyRow(Modifier.fillMaxWidth().selectableGroup(), state = state, contentPadding = PaddingValues(horizontal = 6.dp)) {
        items(labels.size) { index ->
            val chosen = index == active
            val line by animateDpAsState(if (chosen) 24.dp else 0.dp, label = "channel")
            Column(Modifier.selectable(chosen, role = Role.Tab) { onChoose(index) }.heightIn(min = 46.dp)
                .padding(horizontal = 11.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Text(labels[index], style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                    color = if (chosen) TextPrimary else TextTertiary)
                Spacer(Modifier.height(6.dp))
                Box(Modifier.width(line).height(3.dp).background(TextPrimary, CircleShape))
            }
        }
    }
}

@Composable
fun VideoPoster(poster: String, modifier: Modifier, version: Long = 0L) {
    Box(modifier.background(Surface), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.SmartDisplay, null, tint = TextTertiary.copy(.45f), modifier = Modifier.size(36.dp))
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
            Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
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
) {
    val title = video.title.ifBlank { video.tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "视频 ${video.id}" }
    Column(Modifier.fillMaxWidth().clip(posterShape)
        .semantics { if (selecting) selected = checked }
        .combinedClickable(onClickLabel = if (selecting) "切换选择" else "播放", onLongClickLabel = "多选",
            onLongClick = onSelect, onClick = if (selecting && onSelect != null) onSelect else onPlay)) {
        Box(Modifier.fillMaxWidth().aspectRatio(.82f).clip(posterShape)
            .then(if (checked) Modifier.border(2.dp, Accent, posterShape) else Modifier)) {
            VideoPoster(video.poster, Modifier.matchParentSize(), coverVersion)
            if (!selecting) PosterPreview(video)
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(62.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.76f)))))
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (video.pv != null) {
                    Icon(Icons.Rounded.PlayArrow, null, tint = PureWhite, modifier = Modifier.size(16.dp))
                    Text(FormatUtils.fmtCount(video.pv), style = MaterialTheme.typography.labelMedium, color = PureWhite)
                }
                Spacer(Modifier.weight(1f))
                Text(FormatUtils.fmtDuration(video.durationSec), style = MaterialTheme.typography.labelMedium, color = PureWhite)
            }
            if (progress > 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()
                .height(3.dp).align(Alignment.BottomCenter), color = Accent, trackColor = Fill)
            if (selecting) {
                if (checked) Box(Modifier.matchParentSize().background(Accent.copy(.14f)))
                Icon(if (checked) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    null, tint = if (checked) Accent else PureWhite,
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).background(Color.Black.copy(.5f), CircleShape).size(26.dp))
            } else {
                if (badge.isNotEmpty()) Text(badge, style = MaterialTheme.typography.labelSmall, color = PureWhite,
                    modifier = Modifier.padding(10.dp).background(Color.Black.copy(.62f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 3.dp), maxLines = 1)
                LikeButton(liked, onLike, Modifier.align(Alignment.TopEnd))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 2.dp, top = 8.dp, bottom = 3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = TextPrimary,
                    maxLines = if (subtitle.isEmpty()) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
            if (!selecting && onMore != null) IconButton(onMore, Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreHoriz, "更多操作", tint = TextSecondary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
fun GridLoading() {
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(videoColumns(), contentPadding = gridPadding, verticalArrangement = gridGap,
            horizontalArrangement = gridGap, userScrollEnabled = false) {
            items(10) {
                Column {
                    Box(Modifier.fillMaxWidth().aspectRatio(.82f).background(Surface, posterShape))
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth(.7f).height(14.dp).background(Surface, CircleShape))
                }
            }
        }
        CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), strokeWidth = 3.dp)
    }
}
