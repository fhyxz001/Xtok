package com.tw.downloader.ui.screens

import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel

private enum class LibraryTab(val label: String) {
    LIKES("喜欢"), RECENT("最近播放"), LATER("稍后再看"), AUTHORS("关注作者")
}

@Composable
fun ManagerScreen(vm: WaterfallViewModel, onAuthor: (String) -> Unit,
                  onSettings: () -> Unit, onPlay: (VideoEntry, List<VideoEntry>) -> Unit) {
    var selected by rememberSaveable { mutableStateOf(LibraryTab.LIKES) }
    val pages = rememberSaveableStateHolder()
    val swipe = rememberTabSwipe()
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空最近播放？") },
        text = { Text("同时清除续播进度和已看去重记录，不影响喜欢和下载的视频。") },
        confirmButton = { TextButton(onClick = { vm.playbackHistory.clear(); confirmClear = false }) { Text("清空", color = Error) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    LaunchedEffect(Unit) { vm.refreshHistoryState() }
    TabPage {
        PageHeader("我的") {
            ToolButton(AppIcons.Settings, "打开设置", action = onSettings)
        }
        SectionTabs(LibraryTab.entries.map { it.label }, selected.ordinal, swipe) { selected = LibraryTab.entries[it] }
        HorizontalDivider(color = Border)
        pages.SaveableStateProvider(selected.name) {
            Column(Modifier.fillMaxWidth().weight(1f).swipeTabs(swipe, selected.ordinal, LibraryTab.entries.size) {
                selected = LibraryTab.entries[it]
            }) {
                ProfileTab(selected, vm, { confirmClear = true }, onPlay, onAuthor)
            }
        }
    }
}

@Composable
private fun ProfileTab(tab: LibraryTab, vm: WaterfallViewModel, clear: () -> Unit,
                       onPlay: (VideoEntry, List<VideoEntry>) -> Unit, onAuthor: (String) -> Unit) {
    when (tab) {
        LibraryTab.LIKES, LibraryTab.RECENT, LibraryTab.LATER -> {
            val recent = tab == LibraryTab.RECENT
            val later = tab == LibraryTab.LATER
            val videos = if (later) vm.laterVideos else if (recent) vm.playbackHistory.records.map { it.video } else vm.likes.records.map { it.video }
            val hasLocal = videos.any { it.isLocal }
            LaunchedEffect(hasLocal) { if (hasLocal) vm.loadLocalVideos() }
            if (videos.isEmpty()) {
                if (later) EmptyPanel(Icons.Rounded.WatchLater, "还没有稍后再看的视频", "在视频菜单里点「稍后再看」，或从 NAS 网页后台「发到手机」，都会出现在这里。")
                else if (recent) EmptyPanel(AppIcons.History, "还没有播放记录", if (vm.playbackHistory.incognito) "无痕模式下不记录播放历史。" else "实际播放满 2 秒的视频会显示在这里。")
                else EmptyPanel(AppIcons.LikeOutline, "还没有喜欢的视频", "轻点封面上的爱心，或在播放时双击画面。")
            } else key(tab) {
                if (recent) Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                    Text(when {
                        vm.playbackHistory.incognito -> "无痕模式 · 不再新增记录"
                        vm.playbackHistory.persistent -> "最近 50 条 · 保存在此设备"
                        else -> "仅本次使用，最多保留 50 条"
                    }, color = TextTertiary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    PushToNas(vm, videos)
                    TextButton(onClick = clear) { Text("清空") }
                }
                if (!recent) {
                    var confirmDownload by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (later) "${videos.size} 个待看" else "${videos.size} 个喜欢", color = TextTertiary, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f))
                        PushToNas(vm, videos)
                        TextButton(onClick = { confirmDownload = true }) {
                            Icon(AppIcons.Download, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("到手机")
                        }
                    }
                    if (confirmDownload) AlertDialog(
                        onDismissRequest = { confirmDownload = false },
                        title = { Text("下载到手机？") },
                        text = { Text("将列表中的在线视频下载到手机，跳过已经下载、已排队、没有有效链接以及仅存于本地或 NAS 的视频。暂停或失败的任务将重新排队。") },
                        confirmButton = { TextButton(onClick = { confirmDownload = false; vm.downloadVideos(videos) }) { Text("开始下载") } },
                        dismissButton = { TextButton(onClick = { confirmDownload = false }) { Text("取消") } },
                    )
                }
                val gap = Arrangement.spacedBy(2.dp)
                LazyVerticalGrid(GridCells.Fixed(if (LocalConfiguration.current.screenWidthDp < 600) 3 else 5),
                    horizontalArrangement = gap, verticalArrangement = gap, modifier = Modifier.fillMaxSize()) {
                    items(videos, key = { it.likeKey }) { video ->
                        val record = vm.playbackHistory.find(video)
                        Box(Modifier.animateItem().fillMaxWidth().aspectRatio(.75f).clickable(
                            onClickLabel = "播放 ${video.title.ifBlank { video.id }}") { onPlay(video, videos) }) {
                            PlaybackPoster(video.poster, video.posterTitle(), Modifier.matchParentSize(), discoveryKey = video.likeKey)
                            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.72f)))))
                            LikeButton(vm.likes.isLiked(video), { vm.likes.toggle(video) }, Modifier.align(Alignment.TopEnd))
                            Row(Modifier.fillMaxWidth().align(Alignment.BottomStart).padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(AppIcons.PlayOutline, null, tint = PureWhite, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(3.dp))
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
                            CoverProgress(record?.progress ?: 0f, Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
        LibraryTab.AUTHORS -> Authors(vm, onAuthor)
    }
}

/** Pushes the whole list. The confirmation says what will be skipped, because these lists mix sources. */
@Composable
private fun PushToNas(vm: WaterfallViewModel, videos: List<VideoEntry>) {
    val supported = remember(videos, vm.nasDownloads.capabilities) { videos.filter(vm::canUseNas) }
    if (supported.isEmpty()) return
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }, enabled = !vm.pushingToNas) {
        Icon(Icons.Rounded.CloudDownload, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (vm.pushingToNas) "推送中…" else "到 NAS")
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("推送 ${supported.size} 个视频到 NAS？") },
        text = {
            val skipped = videos.size - supported.size
            Text("由 NAS 直接下载，不占手机流量和空间。NAS 已有的不会重复下载。" +
                if (skipped > 0) "另有 $skipped 个本地、NAS 文件或不支持的视频会跳过。" else "")
        },
        confirmButton = { TextButton(onClick = { confirm = false; vm.pushToNas(supported) }) { Text("开始推送") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
    )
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
        EmptyPanel(if (ignored) Icons.Rounded.VisibilityOff else AppIcons.History,
            if (ignored) "没有隐藏的视频" else "没有已删除的记录",
            if (ignored) "在视频菜单中标记不感兴趣后，可在这里恢复。" else "已删除的下载只保留记录，不包含视频文件。")
    } else LazyColumn(contentPadding = gridPadding) {
        items(records, key = { it.id }) { record ->
            Row(Modifier.animateItem().fillMaxWidth().clip(posterShape).clickable(role = Role.Button, onClickLabel = when {
                ignored -> "恢复视频"
                FormatUtils.safeHttpUrl(record.tweetUrl) != null -> "打开原帖"
                else -> "移除下载记录"
            }) {
                if (ignored) vm.restoreIgnored(record)
                else if (FormatUtils.safeHttpUrl(record.tweetUrl) != null) openExternalUrl(context, record.tweetUrl)
                else pending = record
            }.heightIn(min = 56.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
        }, shape = MaterialTheme.shapes.small, enabled = name.trim().trimStart('@').isNotBlank()) {
            Text(if (following) "关注" else "屏蔽")
        }
    }
    if (authors.isEmpty()) EmptyPanel(Icons.Rounded.PeopleOutline, if (following) "还没有关注作者" else "没有屏蔽的作者", "也可以在播放页的更多菜单中管理作者。")
    else LazyColumn(contentPadding = gridPadding) {
        items(authors, key = { it.handle }) { author ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).then(
                if (onAuthor != null) Modifier.clickable(role = Role.Button, onClickLabel = "查看本机收录的视频") {
                    onAuthor(author.handle)
                } else Modifier
            ), verticalAlignment = Alignment.CenterVertically) {
                Text("@${author.displayHandle}", color = TextPrimary, modifier = Modifier.weight(1f)
                    .padding(vertical = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                ToolButton(Icons.AutoMirrored.Rounded.OpenInNew, "打开作者主页", TextSecondary) {
                    openExternalUrl(context, "https://x.com/${author.displayHandle}")
                }
                TextButton(onClick = { vm.setAuthorRelation(author.handle, AuthorRelation.NONE) }) { Text(if (following) "取消关注" else "解除屏蔽") }
            }
        }
    }
}
