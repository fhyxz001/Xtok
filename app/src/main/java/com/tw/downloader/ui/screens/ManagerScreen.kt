package com.tw.downloader.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.tw.downloader.data.model.*
import com.tw.downloader.ui.components.DouyinEaseOut
import com.tw.downloader.ui.components.DouyinGradientButton
import com.tw.downloader.ui.components.DouyinGradients
import com.tw.downloader.ui.components.FilterChipPill
import com.tw.downloader.ui.components.IconCircleButton
import com.tw.downloader.ui.components.LikeButton
import com.tw.downloader.ui.components.bounceClickable
import com.tw.downloader.ui.components.openExternalUrl
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class ManagerTab(val label: String) {
    FOLLOWS("关注"),
    BLOCKS("屏蔽"),
    HISTORY("历史"),
    LIKES("点赞"),
    SETTINGS("设置"),
}

@Composable
fun ManagerScreen(
    vm: WaterfallViewModel,
    onNavigateToProxy: () -> Unit,
    onPlayLiked: (VideoEntry) -> Unit,
) {
    val context = LocalContext.current
    var activeTab by rememberSaveable { mutableStateOf(ManagerTab.HISTORY) }
    var newHandle by remember { mutableStateOf("") }
    var showClearDialog by remember { mutableStateOf(false) }
    var cacheSize by remember { mutableStateOf("计算中…") }
    var refreshCache by remember { mutableIntStateOf(0) }
    LaunchedEffect(refreshCache, vm.clearingCache) {
        cacheSize = if (vm.clearingCache) "清理中…" else withContext(Dispatchers.IO) {
            calcCacheSize(context.cacheDir)
        }
    }

    LaunchedEffect(Unit) {
        vm.refreshHistoryState()
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清除缓存", color = PureWhite) },
            text = { Text("清除视频、缩略图和图片缓存？点赞记录、已下载的视频和自定义封面会保留。", color = TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearAppCache()
                    showClearDialog = false
                }) { Text("清除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }

    if (vm.showUpdateDialog) {
        UpdateDialog(
            checkingUpdate = vm.checkingUpdate,
            updateError = vm.updateError,
            updateDownloading = vm.updateDownloading,
            updateProgress = vm.updateProgress,
            latestVersion = vm.latestVersion,
            latestApkUrl = vm.latestApkUrl,
            onDismiss = { vm.dismissUpdateDialog() },
            onDownload = { vm.downloadUpdate() },
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Background),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .background(DouyinGradients.subtleAmbient),
        )
        Column(modifier = Modifier.fillMaxSize()) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("管理中心", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = PureWhite)
            IconCircleButton(
                onClick = {
                    vm.refreshHistoryState()
                    vm.likes.refresh()
                    refreshCache++
                },
            ) {
                Icon(painter = painterResource(R.drawable.ic_dy_refresh), contentDescription = "刷新", tint = TextPrimary, modifier = Modifier.size(18.dp))
            }
        }

        // Stats Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatTile("已下载", vm.historyStats.downloaded, Success, Modifier.weight(1f))
            StatTile("曾删除", vm.historyStats.deleted, Amber, Modifier.weight(1f))
            StatTile("已忽略", vm.historyStats.ignored, Accent, Modifier.weight(1f))
            StatTile("关注", vm.historyStats.followedAuthors, AccentCyan, Modifier.weight(1f))
            StatTile("屏蔽", vm.historyStats.blockedAuthors, TextSecondary, Modifier.weight(1f))
        }

        Spacer(Modifier.height(8.dp))

        // Segmented Underline Tabs with animated neon gradient bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ManagerTab.entries.forEach { tab ->
                val selected = activeTab == tab
                val label = when (tab) {
                    ManagerTab.FOLLOWS -> "关注 ${vm.follows.size}"
                    ManagerTab.BLOCKS -> "屏蔽 ${vm.blocks.size}"
                    ManagerTab.HISTORY -> "历史 ${vm.historyRecords.size}"
                    ManagerTab.LIKES -> "点赞 ${vm.likes.count}"
                    ManagerTab.SETTINGS -> "设置"
                }
                val textColor by animateColorAsState(
                    targetValue = if (selected) PureWhite else TextSecondary,
                    animationSpec = tween(200, easing = DouyinEaseOut),
                    label = "mgrTabColor",
                )
                val barWidth by animateDpAsState(
                    targetValue = if (selected) 24.dp else 0.dp,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium),
                    label = "mgrTabBar",
                )
                Column(
                    modifier = Modifier.bounceClickable(pressedScale = 0.92f) { activeTab = tab },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = textColor,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    Box(
                        Modifier
                            .width(barWidth)
                            .height(2.8.dp)
                            .clip(RoundedCornerShape(50))
                            .background(DouyinGradients.neonHorizontal)
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Border))

        // Tab Body
        when (activeTab) {
            ManagerTab.FOLLOWS, ManagerTab.BLOCKS -> {
                val isFollow = activeTab == ManagerTab.FOLLOWS
                val list = if (isFollow) vm.follows else vm.blocks
                val relation = if (isFollow) AuthorRelation.FOLLOW else AuthorRelation.BLOCK

                Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    Spacer(Modifier.height(12.dp))
                    // Add Author Row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Fill)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (newHandle.isEmpty()) {
                                Text(
                                    "输入 X 作者 handle，如 alice_dev",
                                    fontSize = 13.sp,
                                    color = TextTertiary,
                                    maxLines = 1,
                                )
                            }
                            BasicTextField(
                                value = newHandle,
                                onValueChange = { newHandle = it },
                                singleLine = true,
                                textStyle = TextStyle(fontSize = 13.5.sp, color = PureWhite),
                                cursorBrush = SolidColor(Accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .height(40.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (newHandle.trim().isNotEmpty()) Accent else Accent.copy(alpha = 0.35f))
                                .clickable(enabled = newHandle.trim().isNotEmpty()) {
                                    vm.setAuthorRelation(newHandle, relation)
                                    newHandle = ""
                                }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (isFollow) "添加关注" else "添加屏蔽",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = PureWhite,
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    if (list.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (isFollow) "暂无关注作者" else "暂无屏蔽作者",
                                fontSize = 13.5.sp,
                                color = TextTertiary,
                            )
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 94.dp),
                        ) {
                            items(list, key = { it.handle }) { author ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Surface)
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable {
                                                openExternalUrl(context, "https://x.com/${author.displayHandle}")
                                            },
                                    ) {
                                        Text(
                                            "@${author.displayHandle}",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = PureWhite,
                                        )
                                        if (author.createdAt.isNotEmpty()) {
                                            Text(author.createdAt, fontSize = 11.sp, color = TextTertiary)
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Fill)
                                            .clickable { vm.setAuthorRelation(author.handle, AuthorRelation.NONE) }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text("移除", fontSize = 12.sp, color = TextPrimary)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            ManagerTab.HISTORY -> {
                Column(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            null to "全部",
                            VideoStatus.DOWNLOADED to "已下载",
                            VideoStatus.DELETED to "已删除",
                            VideoStatus.IGNORED to "已忽略",
                        ).forEach { (status, label) ->
                            FilterChipPill(
                                label = label,
                                active = vm.historyStatusFilter == status,
                                onClick = { vm.setHistoryFilter(status) },
                            )
                        }
                    }

                    if (vm.historyRecords.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("暂无历史记录", fontSize = 13.5.sp, color = TextTertiary)
                        }
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 94.dp),
                        ) {
                            items(vm.historyRecords, key = { it.id }) { rec ->
                                HistoryItemRow(
                                    rec = rec,
                                    onOpenTweet = { openExternalUrl(context, rec.tweetUrl) },
                                    onAllowRedownload = { vm.removeHistoryRecord(rec.id) },
                                )
                            }
                        }
                    }
                }
            }

            ManagerTab.LIKES -> {
                val records = vm.likes.records
                val hasLocal = records.any { it.video.isLocal }
                LaunchedEffect(hasLocal, refreshCache) {
                    if (hasLocal) vm.loadLocalVideos()
                }
                if (records.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("还没有点过赞，试试双击视频或轻点红心", fontSize = 13.sp, color = TextTertiary)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 94.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(records, key = { it.video.likeKey }) { record ->
                            LikedVideoRow(
                                record = record,
                                onPlay = { onPlayLiked(record.video) },
                                onUnlike = { vm.likes.setLiked(record.video, false) },
                            )
                        }
                    }
                }
            }

            ManagerTab.SETTINGS -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 94.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Proxy Card
                    item {
                        val activeScheme = vm.proxyConfig.takeIf { it.enabled }?.let { cfg ->
                            cfg.schemes.find { it.id == cfg.selectedId }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Surface)
                                .border(0.5.dp, Border, RoundedCornerShape(12.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onNavigateToProxy),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("代理设置", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        if (activeScheme != null) {
                                            "已启用：${activeScheme.name} (${activeScheme.host}:${activeScheme.port})"
                                        } else "当前为直连模式",
                                        fontSize = 12.sp,
                                        color = if (activeScheme != null) Success else TextSecondary,
                                    )
                                }
                                Icon(painter = painterResource(R.drawable.ic_dy_chevron_right), contentDescription = null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                            }
                            HorizontalDivider(color = Border, thickness = 0.5.dp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                val probeRes = vm.probeResult
                                Text(
                                    text = probeRes?.let { res ->
                                        if (res.ok) "连通正常 · ${res.elapsedMs}ms"
                                        else "连接失败 · ${res.error?.take(42).orEmpty()}"
                                    } ?: "检测数据源连通性",
                                    fontSize = 12.sp,
                                    color = when {
                                        probeRes == null -> TextSecondary
                                        probeRes.ok -> Success
                                        else -> Accent
                                    },
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Fill)
                                        .clickable(enabled = !vm.probingProxy) { vm.testProxyConnectivity() }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    if (vm.probingProxy) {
                                        CircularProgressIndicator(
                                            color = Accent,
                                            strokeWidth = 1.8.dp,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    } else {
                                        Text(
                                            if (activeScheme != null) "代理检测" else "直连检测",
                                            fontSize = 12.sp,
                                            color = PureWhite,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Per-page selector
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Surface)
                                .border(0.5.dp, Border, RoundedCornerShape(12.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("每次加载数量", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
                            Text(
                                "应用于日/周/月/总榜及分类接口（宝藏/飙升/随机按站点每页返回）",
                                fontSize = 11.5.sp,
                                color = TextTertiary,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ALLOWED_PER_PAGE.forEach { count ->
                                    FilterChipPill(
                                        label = "$count 条",
                                        active = vm.perPage == count,
                                        onClick = { vm.updatePerPage(count) },
                                    )
                                }
                            }
                        }
                    }

                    // Maintenance: Cache + Update
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Surface)
                                .border(0.5.dp, Border, RoundedCornerShape(12.dp)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !vm.checkingUpdate) { vm.checkUpdate() }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("检查更新", fontSize = 14.5.sp, color = TextPrimary)
                                if (vm.checkingUpdate) {
                                    CircularProgressIndicator(
                                        color = Accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    val versionName = remember(context) {
                                        try {
                                            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
                                        } catch (_: Exception) { "" }
                                    }
                                    Text(
                                        if (vm.updateError.isNotEmpty()) "检查失败" else versionName,
                                        fontSize = 12.5.sp,
                                        color = if (vm.updateError.isNotEmpty()) Accent else TextTertiary,
                                    )
                                }
                            }
                            HorizontalDivider(color = Border, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 14.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showClearDialog = true }
                                    .padding(horizontal = 14.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("清除缓存", fontSize = 14.5.sp, color = TextPrimary)
                                Text(cacheSize, fontSize = 13.sp, color = TextSecondary)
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
private fun LikedVideoRow(record: LikeRecord, onPlay: () -> Unit, onUnlike: () -> Unit) {
    val video = record.video
    val source = when {
        video.isNas -> "NAS"
        video.isLocal -> "本地"
        video.tweetAccount.isNotBlank() -> "@${video.tweetAccount}"
        else -> "在线"
    }
    val date = remember(record.likedAt) {
        Instant.ofEpochMilli(record.likedAt).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(Surface).clickable(onClickLabel = "播放", onClick = onPlay).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(60.dp).clip(RoundedCornerShape(6.dp)).background(Fill), Alignment.Center) {
            Icon(painterResource(R.drawable.ic_dy_play), null, tint = TextSecondary, modifier = Modifier.size(20.dp))
            if (video.poster.isNotEmpty()) {
                AsyncImage(
                    model = if (video.poster.startsWith('/')) File(video.poster) else video.poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(video.title.ifBlank { video.id }, fontSize = 13.sp, color = TextPrimary,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("$source · $date", fontSize = 11.sp, color = TextTertiary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        LikeButton(liked = true, onClick = onUnlike)
    }
}

@Composable
private fun StatTile(
    label: String,
    value: Int,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.verticalGradient(
                    listOf(accentColor.copy(alpha = 0.14f), Surface),
                ),
            )
            .border(0.5.dp, accentColor.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
            .padding(vertical = 9.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            value.toString(),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = accentColor,
        )
        Spacer(Modifier.height(1.dp))
        Text(label, fontSize = 10.5.sp, color = TextSecondary, maxLines = 1)
    }
}

@Composable
private fun HistoryItemRow(
    rec: HistoryRecord,
    onOpenTweet: () -> Unit,
    onAllowRedownload: () -> Unit,
) {
    val (badgeText, badgeColor) = when (rec.status) {
        VideoStatus.DOWNLOADED -> "已下载" to Success
        VideoStatus.DELETED -> "已删除" to Amber
        VideoStatus.IGNORED -> "已忽略" to Accent
        else -> rec.status to TextSecondary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Surface)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(badgeColor.copy(alpha = 0.16f))
                .padding(horizontal = 6.dp, vertical = 3.dp),
        ) {
            Text(badgeText, fontSize = 10.5.sp, color = badgeColor, fontWeight = FontWeight.Medium)
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                rec.title.ifEmpty { rec.id },
                fontSize = 13.sp,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                append("#${rec.id}")
                if (rec.tweetAccount.isNotEmpty()) append(" · @${rec.tweetAccount}")
                if (rec.updatedAt.isNotEmpty()) append(" · ${rec.updatedAt.take(16)}")
            }
            Text(meta, fontSize = 10.5.sp, color = TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        if (FormatUtils.safeHttpUrl(rec.tweetUrl) != null) {
            Icon(
                painter = painterResource(R.drawable.ic_dy_share_out),
                contentDescription = "原帖",
                tint = TextSecondary,
                modifier = Modifier
                    .size(16.dp)
                    .clickable(onClick = onOpenTweet),
            )
        }

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Fill)
                .clickable(onClick = onAllowRedownload)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                if (rec.status == VideoStatus.IGNORED) "恢复" else "允许重下",
                fontSize = 11.sp,
                color = TextPrimary,
            )
        }
    }
}

@Composable
fun UpdateDialog(
    checkingUpdate: Boolean,
    updateError: String,
    updateDownloading: Boolean,
    updateProgress: Int,
    latestVersion: String,
    latestApkUrl: String,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    checkingUpdate -> "检查更新"
                    latestApkUrl.isNotEmpty() -> "发现新版本"
                    updateError.isNotEmpty() -> "检查更新"
                    else -> "已是最新版本"
                },
                color = PureWhite,
            )
        },
        text = {
            when {
                checkingUpdate -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Accent,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text("正在检查更新...", fontSize = 13.5.sp, color = TextSecondary)
                    }
                }
                updateError.isNotEmpty() -> {
                    Text(updateError, fontSize = 13.5.sp, color = Accent)
                }
                updateDownloading -> {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("正在下载 $latestVersion...", fontSize = 13.5.sp, color = TextSecondary)
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { updateProgress / 100f },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                            color = Accent,
                            trackColor = Fill,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("$updateProgress%", fontSize = 12.sp, color = TextTertiary)
                    }
                }
                latestApkUrl.isEmpty() -> {
                    Text("当前已是最新版本 ($latestVersion)", fontSize = 13.5.sp, color = TextSecondary)
                }
                else -> {
                    Column {
                        Text("新版本: $latestVersion", fontSize = 14.sp, color = PureWhite)
                        Spacer(Modifier.height(4.dp))
                        Text("是否下载更新？", fontSize = 13.5.sp, color = TextSecondary)
                    }
                }
            }
        },
        confirmButton = {
            if (latestApkUrl.isNotEmpty() && !updateDownloading) {
                TextButton(onClick = onDownload) { Text(if (updateError.isEmpty()) "下载" else "重试", color = Accent) }
            }
        },
        dismissButton = {
            if (!updateDownloading) {
                TextButton(onClick = onDismiss) {
                    Text(if (latestApkUrl.isNotEmpty() && updateError.isEmpty()) "取消" else "关闭", color = TextSecondary)
                }
            }
        },
        containerColor = Surface,
    )
}

private fun calcCacheSize(dir: File): String {
    val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    return FormatUtils.fmtFileSize(bytes).ifEmpty { "0 B" }
}
