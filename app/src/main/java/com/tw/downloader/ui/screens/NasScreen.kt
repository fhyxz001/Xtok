package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.annotation.DrawableRes
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasEntry
import com.tw.downloader.ui.components.DouyinGradientButton
import com.tw.downloader.ui.components.DouyinGradients
import com.tw.downloader.ui.components.DouyinLoadingDots
import com.tw.downloader.ui.components.FilterChipPill
import com.tw.downloader.ui.components.IconCircleButton
import com.tw.downloader.ui.components.LikeButton
import com.tw.downloader.ui.components.bounceClickable
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.VideoLikes
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NasScreen(
    vm: NasViewModel,
    likes: VideoLikes,
    onAddConnection: () -> Unit,
    onEditConnection: (NasConnection) -> Unit,
    onPlay: (List<VideoEntry>, Int, String) -> Unit,
) {
    val pullState = rememberPullToRefreshState()
    val conn = vm.connection
    val entries = vm.entries
    val playable = remember(entries) { vm.playableEntries }

    LaunchedEffect(Unit) { vm.ensureLoaded() }

    Box(modifier = Modifier.fillMaxSize().background(Background)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .background(DouyinGradients.subtleAmbient),
        )
        Column(modifier = Modifier.fillMaxSize()) {
            // ── Header ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("NAS", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = PureWhite)
                if (conn != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        conn.name,
                        fontSize = 12.sp,
                        color = TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconCircleButton(onClick = onAddConnection) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_tab_nas_off),
                            contentDescription = "添加连接",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (conn != null) {
                        IconCircleButton(onClick = { onEditConnection(conn) }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_dy_edit),
                                contentDescription = "编辑连接",
                                tint = TextPrimary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        IconCircleButton(onClick = { vm.refresh() }, enabled = !vm.loading) {
                            Icon(
                                painter = painterResource(R.drawable.ic_dy_refresh),
                                contentDescription = "刷新",
                                tint = TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            // ── Connection switcher ──
            if (vm.connections.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    vm.connections.forEach { item ->
                        FilterChipPill(
                            label = item.name,
                            active = item.id == vm.selectedConnectionId,
                            onClick = { vm.selectConnection(item.id) },
                        )
                    }
                }
            }

            // ── Breadcrumb ──
            if (conn != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val crumbs = remember(vm.currentPath) {
                        buildList {
                            add("根目录" to "")
                            var acc = ""
                            vm.currentPath.split('/').filter { it.isNotEmpty() }.forEach { seg ->
                                acc = if (acc.isEmpty()) seg else "$acc/$seg"
                                add(seg to acc)
                            }
                        }
                    }
                    crumbs.forEachIndexed { index, (label, path) ->
                        if (index > 0) {
                            Text("/", fontSize = 12.sp, color = TextTertiary, modifier = Modifier.padding(horizontal = 3.dp))
                        }
                        val active = path == vm.currentPath
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            color = if (active) PureWhite else TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = !active) { vm.enterDirectory(path) }
                                .padding(horizontal = 4.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Border))

            // ── Content ──
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    conn == null -> NasEmptyState(
                        iconRes = R.drawable.ic_dy_tab_nas_off,
                        title = "连接局域网 NAS",
                        subtitle = "支持 WebDAV 与 SMB 共享目录，读入后可直接竖滑刷片",
                        actionLabel = "添加连接",
                        onAction = onAddConnection,
                    )

                    vm.loading && entries.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                DouyinLoadingDots(dotSize = 9.dp, spread = 11.dp)
                                Spacer(Modifier.height(10.dp))
                                Text("正在读取目录…", fontSize = 13.sp, color = TextSecondary)
                            }
                        }
                    }

                    vm.error.isNotEmpty() -> {
                        Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_dy_cloud_off),
                                    contentDescription = null,
                                    tint = Accent,
                                    modifier = Modifier.size(34.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    vm.error,
                                    fontSize = 13.sp,
                                    color = Accent,
                                    lineHeight = 19.sp,
                                )
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    "重试",
                                    fontSize = 13.sp,
                                    color = PureWhite,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Fill)
                                        .clickable { vm.refresh() }
                                        .padding(horizontal = 18.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }

                    entries.isEmpty() -> NasEmptyState(
                        iconRes = R.drawable.ic_dy_folder,
                        title = "这里还没有视频",
                        subtitle = if (vm.currentPath.isEmpty()) "在当前共享根目录中未找到视频文件"
                        else "返回上一级，或检查共享与根路径设置",
                        actionLabel = if (vm.currentPath.isEmpty()) "刷新" else "返回上一级",
                        onAction = { if (vm.currentPath.isEmpty()) vm.refresh() else vm.goUp() },
                    )

                    else -> {
                        PullToRefreshBox(
                            isRefreshing = vm.loading && entries.isNotEmpty(),
                            onRefresh = { vm.refresh() },
                            state = pullState,
                            modifier = Modifier.fillMaxSize(),
                            indicator = {
                                PullToRefreshDefaults.Indicator(
                                    state = pullState,
                                    isRefreshing = vm.loading && entries.isNotEmpty(),
                                    modifier = Modifier.align(Alignment.TopCenter),
                                    containerColor = Surface,
                                    color = Accent,
                                )
                            },
                        ) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(2),
                                contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 94.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                itemsIndexed(entries, key = { _, item -> item.path }) { _, entry ->
                                    if (entry.isDirectory) {
                                        NasFolderCard(
                                            entry = entry,
                                            onClick = { vm.enterDirectory(entry.path) },
                                        )
                                    } else {
                                        val key = vm.thumbKey(entry)
                                        val thumb = vm.thumbPaths[key]
                                        val durationMs = vm.durationsMs[key]
                                        val video = remember(conn, entry, thumb, durationMs) { vm.videoEntry(entry) }
                                            ?: return@itemsIndexed
                                        LaunchedEffect(vm.loadGeneration, vm.selectedConnectionId, entry.path) {
                                            vm.ensureThumb(entry)
                                        }
                                        NasVideoCard(
                                            entry = entry,
                                            thumbPath = thumb,
                                            durationMs = durationMs,
                                            isLiked = likes.isLiked(video),
                                            onToggleLike = { likes.toggle(video) },
                                            onClick = {
                                                val videos = playable.mapNotNull(vm::videoEntry)
                                                val index = playable.indexOfFirst { it.path == entry.path }
                                                if (videos.isNotEmpty() && index >= 0) {
                                                    onPlay(videos, index, vm.selectedConnectionId)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NasEmptyState(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painter = painterResource(iconRes), contentDescription = null, tint = TextTertiary, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(12.dp))
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = TextPrimary)
            Spacer(Modifier.height(5.dp))
            Text(subtitle, fontSize = 12.5.sp, color = TextTertiary)
            Spacer(Modifier.height(18.dp))
            DouyinGradientButton(
                text = actionLabel,
                onClick = onAction,
                height = 40.dp,
            )
        }
    }
}

@Composable
private fun NasFolderCard(
    entry: NasEntry,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().bounceClickable(pressedScale = 0.96f, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.linearGradient(listOf(SurfaceVariant, Surface)),
                )
                .border(0.5.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_dy_folder),
                contentDescription = null,
                tint = Amber,
                modifier = Modifier.size(42.dp),
            )
        }
        Text(
            text = entry.name,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
    }
}

@Composable
private fun NasVideoCard(
    entry: NasEntry,
    thumbPath: String?,
    durationMs: Long?,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().bounceClickable(pressedScale = 0.96f, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(12.dp))
                .background(Surface)
                .border(0.5.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(12.dp)),
        ) {
            if (!thumbPath.isNullOrEmpty()) {
                AsyncImage(
                    model = File(thumbPath),
                    contentDescription = entry.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_play),
                            contentDescription = null,
                            tint = PureWhite.copy(alpha = 0.25f),
                            modifier = Modifier.size(32.dp),
                        )
                        if (entry.size > 0) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                FormatUtils.fmtFileSize(entry.size),
                                fontSize = 10.sp,
                                color = TextTertiary,
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(52.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        ),
                    ),
            )

            if (entry.size > 0) {
                Text(
                    FormatUtils.fmtFileSize(entry.size),
                    fontSize = 10.5.sp,
                    color = PureWhite.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.align(Alignment.BottomStart).padding(7.dp),
                )
            }

            LikeButton(isLiked, onToggleLike, Modifier.align(Alignment.TopEnd).padding(6.dp))

            val durSec = durationMs?.let { (it / 1000L).coerceAtLeast(1L) }
            if (durSec != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        FormatUtils.fmtDuration(durSec),
                        fontSize = 10.sp,
                        color = PureWhite.copy(alpha = 0.92f),
                    )
                }
            }
        }

        Text(
            text = entry.name,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        Text(
            text = "NAS · 点击竖滑播放",
            fontSize = 10.5.sp,
            color = TextTertiary,
            modifier = Modifier.padding(top = 2.dp, start = 2.dp, bottom = 2.dp),
        )
    }
}
