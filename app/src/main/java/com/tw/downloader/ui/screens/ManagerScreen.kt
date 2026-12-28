package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class LibraryTab(val label: String) {
    LIKES("喜欢"), RECENT("最近播放"), HISTORY("下载记录"), AUTHORS("作者")
}

@Composable
fun ManagerScreen(vm: WaterfallViewModel, onSearch: () -> Unit, onLibrary: () -> Unit, onSettings: () -> Unit, onPlay: (VideoEntry, List<VideoEntry>) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(LibraryTab.LIKES) }
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("清空最近播放？") },
        text = { Text("同时清除续播进度和已看去重记录，不影响喜欢和下载的视频。") },
        confirmButton = { TextButton(onClick = { vm.playbackHistory.clear(); confirmClear = false }) { Text("清空", color = Error) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } })
    LaunchedEffect(Unit) { vm.refreshHistoryState() }
    TabPage {
        PageHeader("我的") {
            ToolButton(Icons.Rounded.Search, "全局搜索", action = onSearch)
            TextButton(onClick = onLibrary) { Text("我的收藏") }
            ToolButton(Icons.Rounded.Settings, "设置", action = onSettings)
        }
        SectionTabs(LibraryTab.entries.map { it.label }, tab.ordinal) { tab = LibraryTab.entries[it] }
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
                        TextButton(onClick = { confirmClear = true }) { Text("清空") }
                    }
                    LazyColumn(contentPadding = gridPadding, modifier = Modifier.fillMaxSize()) {
                        items(videos, key = { it.likeKey }) { video ->
                            val record = vm.playbackHistory.find(video)
                            val source = when {
                                video.isNas -> "NAS"
                                video.isLocal -> "本地"
                                video.tweetAccount.isNotBlank() -> "@${video.tweetAccount}"
                                else -> "在线"
                            }
                            val time = if (record != null && record.resumeMs > 0) "续播 ${FormatUtils.fmtDurationMs(record.resumeMs)}"
                                else FormatUtils.fmtDuration(video.durationSec)
                            Row(Modifier.fillMaxWidth().clip(posterShape).clickable(onClickLabel = "播放") { onPlay(video, videos) }
                                .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(110.dp, 74.dp).clip(RoundedCornerShape(10.dp))) {
                                    VideoPoster(video.poster, Modifier.matchParentSize())
                                    if (record != null) LinearProgressIndicator(progress = { record.progress },
                                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp), trackColor = Fill)
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(video.title.ifBlank { video.id }, color = TextPrimary, style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(listOf(source, time).filter(String::isNotEmpty).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                LikeButton(vm.likes.isLiked(video), { vm.likes.toggle(video) })
                            }
                        }
                    }
                }
            }
            LibraryTab.HISTORY -> DownloadHistory(vm)
            LibraryTab.AUTHORS -> Authors(vm)
        }
    }
}

@Composable
private fun DownloadHistory(vm: WaterfallViewModel) {
    val context = LocalContext.current
    val stats = vm.historyStats
    var pending by remember { mutableStateOf<HistoryRecord?>(null) }
    pending?.let { record ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("移除下载记录？") },
            text = { Text("只移除这条记录，不删除本地文件。之后可以重新下载。") },
            confirmButton = { TextButton(onClick = { vm.removeHistoryRecord(record.id); pending = null }) { Text("移除", color = Error) } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } })
    }
    LazyRow(contentPadding = PaddingValues(horizontal = pageGutter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(listOf(null to "全部", VideoStatus.DOWNLOADED to "已下载 ${stats.downloaded}",
            VideoStatus.DELETED to "已删除 ${stats.deleted}", VideoStatus.IGNORED to "已忽略 ${stats.ignored}")) { (status, title) ->
            FilterChipPill(title, vm.historyStatusFilter == status) { vm.setHistoryFilter(status) }
        }
    }
    if (vm.historyRecords.isEmpty()) EmptyPanel(Icons.Rounded.History, "暂无记录", "下载、删除或忽略视频后可以在这里管理。")
    else LazyColumn(contentPadding = gridPadding) {
        items(vm.historyRecords, key = { it.id }) { record ->
            val ignored = record.status == VideoStatus.IGNORED
            val state = when (record.status) {
                VideoStatus.DOWNLOADED -> "已下载"
                VideoStatus.DELETED -> "已删除"
                else -> "已忽略"
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                VideoPoster(record.thumbnail, Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(record.title.ifBlank { record.id }, style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("$state  ${record.updatedAt.take(10)}", style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
                }
                if (FormatUtils.safeHttpUrl(record.tweetUrl) != null) ToolButton(Icons.AutoMirrored.Rounded.OpenInNew, "原帖", TextSecondary) { openExternalUrl(context, record.tweetUrl) }
                TextButton(onClick = { if (ignored) vm.removeHistoryRecord(record.id) else pending = record }) { Text(if (ignored) "恢复" else "移除") }
            }
        }
    }
}

@Composable
private fun Authors(vm: WaterfallViewModel) {
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    var following by rememberSaveable { mutableStateOf(true) }
    var name by rememberSaveable { mutableStateOf("") }
    val authors = if (following) vm.follows else vm.blocks
    Row(Modifier.padding(horizontal = pageGutter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChipPill("关注 ${vm.follows.size}", following) { following = true }
        FilterChipPill("屏蔽 ${vm.blocks.size}", !following) { following = false }
    }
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
                    .clickable { openExternalUrl(context, "https://x.com/${author.displayHandle}") }.padding(vertical = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { vm.setAuthorRelation(author.handle, AuthorRelation.NONE) }) { Text(if (following) "取消关注" else "解除屏蔽") }
            }
        }
    }
}

@Composable
fun SettingsScreen(vm: WaterfallViewModel, onBack: () -> Unit, onProxy: () -> Unit) {
    val context = LocalContext.current
    var clear by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var disablePersistence by remember { mutableStateOf(false) }
    if (options) PlaybackOptionsSheet(vm, landscape = false) { options = false }
    if (disablePersistence) AlertDialog(onDismissRequest = { disablePersistence = false },
        title = { Text("改为仅本次使用？") },
        text = { Text("这会清除磁盘上的播放历史、续播进度和已看记录。本次使用仍可查看，重启后不再保留。") },
        confirmButton = { TextButton(onClick = { vm.playbackStore.setPersistence(false); disablePersistence = false }) { Text("确认清除", color = Error) } },
        dismissButton = { TextButton(onClick = { disablePersistence = false }) { Text("取消") } })
    if (speed) SpeedSheet(vm) { speed = false }
    var cacheSize by remember { mutableStateOf("计算中…") }
    LaunchedEffect(vm.clearingCache) {
        cacheSize = if (vm.clearingCache) "清理中…" else withContext(Dispatchers.IO) { calcCacheSize(context.cacheDir) }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("清除缓存？") },
        text = { Text("清理视频和图片缓存，保留已下载的视频、喜欢记录和自定义封面。") },
        confirmButton = { TextButton(onClick = { vm.clearAppCache(); clear = false }) { Text("清除", color = Error) } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text("取消") } })
    if (vm.showUpdateDialog) UpdateDialog(vm.checkingUpdate, vm.updateError, vm.updateDownloading, vm.updateProgress,
        vm.latestVersion, vm.latestApkUrl, vm::dismissUpdateDialog, vm::downloadUpdate)
    Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding()) {
        SubpageHeader("设置", onBack)
        LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
            item { PersonalOptions(vm) }
            item {
                Column(Modifier.background(Surface, posterShape)) {
                    ActionRow(Icons.AutoMirrored.Rounded.VolumeOff, "默认静音", detail = if (vm.playerPrefs.muted) "开启" else "关闭", onClick = vm::togglePlayerMuted)
                    ActionRow(Icons.Rounded.Tune, "播放方式、画面和手势", detail = vm.playerPrefs.mode.label) { options = true }
                    ActionRow(Icons.Rounded.Speed, "播放速度", detail = vm.playerPrefs.playbackRate.rateLabel()) { speed = true }
                }
            }
            item {
                Column(Modifier.background(Surface, posterShape)) {
                    val history = vm.playbackHistory
                    ActionRow(Icons.Rounded.VisibilityOff, "无痕模式", detail = if (history.incognito) "开启" else "关闭") {
                        vm.setIncognito(!history.incognito)
                    }
                    Text("开启后不新增搜索记录、播放记录、续播进度或已看标记，不预加载或缓存视频。已有记录和主动下载不受影响。",
                        style = MaterialTheme.typography.bodySmall, color = TextTertiary, modifier = Modifier.padding(horizontal = 20.dp))
                    ActionRow(Icons.Rounded.History, "播放历史", detail = if (history.persistent) "保存在此设备" else "仅本次使用") {
                        if (history.persistent) disablePersistence = true else vm.playbackStore.setPersistence(true)
                    }
                    if (vm.playbackStore.storageError) Text("播放记录读写失败，请检查设备存储空间。", color = Error, modifier = Modifier.padding(16.dp))
                }
            }
            item {
                Column(Modifier.background(Surface, posterShape)) {
                    ActionRow(Icons.Rounded.Wifi, "仅 Wi-Fi 预加载", detail = if (vm.playerPrefs.wifiOnly) "开启" else "关闭") {
                        vm.updatePlayerPrefs(vm.playerPrefs.copy(wifiOnly = !vm.playerPrefs.wifiOnly))
                    }
                    val proxy = vm.proxyConfig.takeIf { it.enabled }?.let { cfg -> cfg.schemes.find { it.id == cfg.selectedId } }
                    ActionRow(Icons.Rounded.Language, "代理设置", detail = proxy?.name ?: "直连", onClick = onProxy)
                    Text("每页加载数量", modifier = Modifier.padding(start = 20.dp, top = 10.dp), color = TextPrimary)
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ALLOWED_PER_PAGE) { count -> FilterChipPill("$count", count == vm.perPage) { vm.updatePerPage(count) } }
                    }
                }
            }
            item {
                Column(Modifier.background(Surface, posterShape)) {
                    ActionRow(Icons.Rounded.CleaningServices, "清除缓存", detail = cacheSize) { if (!vm.clearingCache) clear = true }
                    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
                    ActionRow(Icons.Rounded.SystemUpdate, "检查更新", detail = if (vm.checkingUpdate) "检查中…" else version) { if (!vm.checkingUpdate) vm.checkUpdate() }
                }
            }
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
                color = TextPrimary,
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
                    Text(updateError, fontSize = 13.5.sp, color = Error)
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
                        Text("新版本: $latestVersion", fontSize = 14.sp, color = TextPrimary)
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
