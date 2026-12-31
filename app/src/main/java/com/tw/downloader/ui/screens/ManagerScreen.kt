package com.tw.downloader.ui.screens

import androidx.compose.foundation.border
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.tw.downloader.viewmodel.DownloadTab
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.model.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel

private enum class LibraryTab(val label: String) {
    LIKES("喜欢"), RECENT("最近播放"), AUTHORS("关注作者")
}

@Composable
fun ManagerScreen(vm: WaterfallViewModel, onSearch: () -> Unit, onAuthor: (String) -> Unit,
                  onSettings: () -> Unit, onPlay: (VideoEntry, List<VideoEntry>) -> Unit) {
    var selected by rememberSaveable { mutableStateOf(LibraryTab.LIKES) }
    val pages = rememberSaveableStateHolder()
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空最近播放？") },
        text = { Text("同时清除续播进度和已看去重记录，不影响喜欢和下载的视频。") },
        confirmButton = { TextButton(onClick = { vm.playbackHistory.clear(); confirmClear = false }) { Text("清空", color = Error) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    LaunchedEffect(Unit) { vm.refreshHistoryState() }
    TabPage {
        ProfileHeader(vm, onSearch, onSettings) { selected = it }
        SectionTabs(LibraryTab.entries.map { it.label }, selected.ordinal) { selected = LibraryTab.entries[it] }
        HorizontalDivider(color = Border)
        pages.SaveableStateProvider(selected.name) {
            Column(Modifier.fillMaxWidth().weight(1f)) {
                ProfileTab(selected, vm, { confirmClear = true }, onPlay, onAuthor)
            }
        }
    }
}

@Composable
private fun ProfileHeader(vm: WaterfallViewModel, search: () -> Unit, settings: () -> Unit,
                          select: (LibraryTab) -> Unit) {
    val compact = LocalConfiguration.current.screenHeightDp < 540
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = pageGutter, end = 6.dp, top = if (compact) 0.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(if (compact) 40.dp else 64.dp)
                    .clip(CircleShape)
                    .background(Surface)
                    .border(1.5.dp, BorderStrong, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Person,
                    null,
                    tint = TextPrimary,
                    modifier = Modifier.size(if (compact) 22.dp else 32.dp),
                )
            }
            Column(Modifier.weight(1f).padding(start = 13.dp)) {
                Text("我的主页", color = TextPrimary, style = MaterialTheme.typography.headlineLarge, maxLines = 1)
                if (!compact) Text(if (vm.playbackHistory.incognito) "无痕模式" else "Xtok · 本机资料",
                    color = TextSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
            ToolButton(Icons.Rounded.Search, "全局搜索", action = search)
            ToolButton(Icons.Rounded.Settings, "打开设置", action = settings)
        }
        if (!compact) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp)) {
            @Composable fun RowScope.stat(title: String, count: Int, action: () -> Unit) {
                Column(Modifier.weight(1f).clickable(onClick = action).padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(count.toString(), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                    Text(title, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }
            stat("喜欢", vm.likes.count) { select(LibraryTab.LIKES) }
            stat("关注", vm.follows.size) { select(LibraryTab.AUTHORS) }
            stat("已下载", vm.historyStats.downloaded) { vm.showDownloads(DownloadTab.COMPLETED) }
        }
    }
}

@Composable
private fun ProfileTab(tab: LibraryTab, vm: WaterfallViewModel, clear: () -> Unit,
                       onPlay: (VideoEntry, List<VideoEntry>) -> Unit, onAuthor: (String) -> Unit) {
    when (tab) {
        LibraryTab.LIKES, LibraryTab.RECENT -> {
            val recent = tab == LibraryTab.RECENT
            val videos = if (recent) vm.playbackHistory.records.map { it.video } else vm.likes.records.map { it.video }
            val hasLocal = videos.any { it.isLocal }
            LaunchedEffect(hasLocal) { if (hasLocal) vm.loadLocalVideos() }
            if (videos.isEmpty()) {
                if (recent) EmptyPanel(Icons.Rounded.History, "还没有播放记录", if (vm.playbackHistory.incognito) "无痕模式下不记录播放历史。" else "实际播放满 2 秒的视频会显示在这里。")
                else EmptyPanel(Icons.Rounded.FavoriteBorder, "还没有喜欢的视频", "轻点封面上的爱心，或在播放时双击画面。")
            } else key(tab) {
                if (recent) Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        vm.playbackHistory.incognito -> "无痕模式 · 不再新增记录"
                        vm.playbackHistory.persistent -> "最近 50 条 · 保存在此设备"
                        else -> "仅本次使用，最多保留 50 条"
                    }, color = TextTertiary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = clear) { Text("清空") }
                }
                if (!recent) {
                    var confirmDownload by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                        Text("${videos.size} 个喜欢", color = TextTertiary, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { confirmDownload = true }) {
                            Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("批量下载到手机")
                        }
                    }
                    if (confirmDownload) AlertDialog(
                        onDismissRequest = { confirmDownload = false },
                        title = { Text("下载喜欢的视频？") },
                        text = { Text("将喜欢的在线视频下载到手机，跳过已经下载、已排队、没有有效链接以及仅存于本地或 NAS 的视频。暂停或失败的任务将重新排队。") },
                        confirmButton = { TextButton(onClick = { confirmDownload = false; vm.downloadVideos(videos) }) { Text("开始下载") } },
                        dismissButton = { TextButton(onClick = { confirmDownload = false }) { Text("取消") } },
                    )
                }
                val gap = Arrangement.spacedBy(2.dp)
                LazyVerticalGrid(GridCells.Fixed(if (LocalConfiguration.current.screenWidthDp < 600) 3 else 5),
                    horizontalArrangement = gap, verticalArrangement = gap, modifier = Modifier.fillMaxSize()) {
                    items(videos, key = { it.likeKey }) { video ->
                        val record = vm.playbackHistory.find(video)
                        Box(Modifier.fillMaxWidth().aspectRatio(.75f).clickable(
                            onClickLabel = "播放 ${video.title.ifBlank { video.id }}") { onPlay(video, videos) }) {
                            VideoPoster(video.poster, Modifier.matchParentSize())
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.72f)))))
                            LikeButton(vm.likes.isLiked(video), { vm.likes.toggle(video) }, Modifier.align(Alignment.TopEnd))
                            Row(Modifier.fillMaxWidth().align(Alignment.BottomStart).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.PlayArrow, null, tint = PureWhite, modifier = Modifier.size(16.dp))
                                val label = when {
                                    record != null && record.resumeMs > 0 -> FormatUtils.fmtDurationMs(record.resumeMs)
                                    video.pv != null -> FormatUtils.fmtCount(video.pv)
                                    video.durationSec != null -> FormatUtils.fmtDuration(video.durationSec)
                                    video.isLocal -> "本地"
                                    video.isNas -> "NAS"
                                    else -> video.tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" }.orEmpty()
                                }
                                Text(label, color = PureWhite, style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (record != null) LinearProgressIndicator(progress = { record.progress }, color = Heart,
                                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp), trackColor = Fill)
                        }
                    }
                }
            }
        }
        LibraryTab.AUTHORS -> Authors(vm, onAuthor)
    }
}

@Composable
internal fun ContentPreferences(vm: WaterfallViewModel, back: () -> Unit) {
    var blocked by rememberSaveable { mutableStateOf(false) }
    var resetLearning by rememberSaveable { mutableStateOf(false) }
    val interests = vm.recommendations
    if (resetLearning) AlertDialog(
        onDismissRequest = { resetLearning = false }, title = { Text("清除推荐偏好？") },
        text = { Text("清除本机学习的推荐偏好，不影响喜欢、关注和观看历史。若学习仍开启，之后会重新学习。") },
        confirmButton = { TextButton({ interests.clear(); resetLearning = false }) { Text("清除", color = Error) } },
        dismissButton = { TextButton({ resetLearning = false }) { Text("取消") } },
    )
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().background(Background)) {
        SubpageHeader("内容偏好", back)
        SettingsGroup("推荐") {
            SettingSwitch(Icons.Rounded.AutoAwesome, "在本机学习推荐偏好", interests.enabled,
                if (vm.playbackHistory.incognito) "无痕模式下暂停学习" else "仅用于推荐频道，不上传观看偏好") { interests.enable(it) }
            if (interests.hasLearnedPreferences) {
                ActionRow(Icons.Rounded.RestartAlt, "清除推荐偏好") { resetLearning = true }
            }
        }
        SectionTabs(listOf("不感兴趣 ${vm.historyStats.ignored}", "屏蔽作者 ${vm.blocks.size}"),
            if (blocked) 1 else 0) { blocked = it == 1 }
        if (blocked) Authors(vm, null) else HistoryRecords(vm, VideoStatus.IGNORED)
    }
}

@Composable
internal fun HistoryRecords(vm: WaterfallViewModel, status: String) {
    val ignored = status == VideoStatus.IGNORED
    LaunchedEffect(status) { vm.setHistoryFilter(status) }
    val records = vm.historyRecords.filter { it.status == status }
    val context = LocalContext.current
    var pending by remember { mutableStateOf<HistoryRecord?>(null) }
    pending?.let { record -> RemoveRecordDialog(vm, record) { pending = null } }
    if (records.isEmpty()) {
        EmptyPanel(if (ignored) Icons.Rounded.VisibilityOff else Icons.Rounded.History,
            if (ignored) "没有隐藏的视频" else "没有已删除的记录",
            if (ignored) "在视频菜单中标记不感兴趣后，可在这里恢复。" else "已删除的下载只保留记录，不包含视频文件。")
    } else LazyColumn(contentPadding = gridPadding) {
        items(records, key = { it.id }) { record ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                VideoPoster(record.thumbnail, Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(record.title.ifBlank { record.id }, style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(record.updatedAt.take(10), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
                }
                if (FormatUtils.safeHttpUrl(record.tweetUrl) != null) ToolButton(Icons.AutoMirrored.Rounded.OpenInNew,
                    "原帖", TextSecondary) { openExternalUrl(context, record.tweetUrl) }
                TextButton(onClick = { if (ignored) vm.restoreIgnored(record) else pending = record }) {
                    Text(if (ignored) "恢复" else "移除记录")
                }
            }
        }
    }
}

@Composable
internal fun RemoveRecordDialog(vm: WaterfallViewModel, record: HistoryRecord, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("移除下载记录？") },
        text = { Text("只移除这条记录，不删除本地文件。之后可以重新下载。") },
        confirmButton = { TextButton(onClick = { vm.removeHistoryRecord(record.id); close() }) { Text("移除", color = Error) } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
private fun Authors(vm: WaterfallViewModel, onAuthor: ((String) -> Unit)?) {
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val following = onAuthor != null
    var name by rememberSaveable { mutableStateOf("") }
    val authors = if (following) vm.follows else vm.blocks
    Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.weight(1f), shape = posterShape,
            placeholder = { Text("输入作者账号", color = TextTertiary) }, prefix = { Text("@") })
        Spacer(Modifier.width(10.dp))
        Button(onClick = {
            vm.setAuthorRelation(name, if (following) AuthorRelation.FOLLOW else AuthorRelation.BLOCK)
            focus.clearFocus(); name = ""
        }, enabled = name.trim().trimStart('@').isNotBlank()) { Text(if (following) "关注" else "屏蔽") }
    }
    if (authors.isEmpty()) EmptyPanel(Icons.Rounded.PeopleOutline, if (following) "还没有关注作者" else "没有屏蔽的作者", "也可以在播放页的更多菜单中管理作者。")
    else LazyColumn(contentPadding = gridPadding) {
        items(authors, key = { it.handle }) { author ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("@${author.displayHandle}", color = TextPrimary, modifier = Modifier.weight(1f)
                    .then(if (onAuthor != null) Modifier.clickable(onClickLabel = "查看本机收录的视频") {
                        onAuthor(author.handle)
                    } else Modifier).padding(vertical = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                ToolButton(Icons.AutoMirrored.Rounded.OpenInNew, "打开作者主页", TextSecondary) {
                    openExternalUrl(context, "https://x.com/${author.displayHandle}")
                }
                TextButton(onClick = { vm.setAuthorRelation(author.handle, AuthorRelation.NONE) }) { Text(if (following) "取消关注" else "解除屏蔽") }
            }
        }
    }
}
