package com.tw.downloader.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.HistoryRecord
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.viewmodel.DownloadTab
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.data.download.DownloadTask
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadScreen(vm: WaterfallViewModel, play: (LocalMediaItem) -> Unit,
                            playNasDownload: (VideoEntry) -> Unit, onBrowseDownloads: () -> Unit) {
    if (vm.nasDownloadTab) {
        NasRemoteDownloadScreen(vm.nasDownloads, { vm.nasDownloadTab = false; vm.nasDownloadFocus = null },
            playNasDownload, vm.nasDownloadFocus, { vm.nasDownloadFocus = null })
        return
    }
    val queue = vm.downloads
    val failed = queue.tasks.filter { it.failure.isNotEmpty() }
    val pending = queue.tasks.filter { it.failure.isEmpty() }
    val tab = vm.downloadTab
    val completed = vm.completedDownloads
    var settings by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf<DownloadTask?>(null) }
    var detail by remember { mutableStateOf<DownloadTask?>(null) }
    var remove by remember { mutableStateOf<HistoryRecord?>(null) }
    LaunchedEffect(Unit) { vm.refreshHistoryState(); vm.loadLocalVideos() }
    TabPage {
        PageHeader("下载中心") {
            ToolButton(AppIcons.Settings, "下载设置") { settings = true }
        }
        SectionTabs(downloadDestinations, 0) { if (it == 1) vm.nasDownloadTab = true }
        FilterTabs(listOf("任务 ${pending.size}", "已完成 ${completed.size}", "失败 ${failed.size}", "已删除"), tab.ordinal) {
            vm.downloadTab = DownloadTab.entries[it]
            vm.downloadFocus = null
        }
        if (queue.error.isNotBlank()) ActionRow(AppIcons.Refresh, queue.error, Error, "重试") { queue.restore() }
        if (tab == DownloadTab.TASKS && pending.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                val speed = FormatUtils.fmtFileSize(queue.speed)
                Text(if (queue.activeCount > 0) "${queue.activeCount} 个下载中 · $speed/s" else "${pending.size} 个任务",
                    Modifier.weight(1f), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { queue.pause() }, enabled = queue.pending) { Text("全部暂停") }
                TextButton(onClick = { queue.resume() }, enabled = pending.any { it.paused }) { Text("全部继续") }
            }
            DownloadProgress(queue.percent)
        } else if (tab == DownloadTab.FAILED && failed.isNotEmpty()) {
            TextButton(onClick = { queue.retryFailed(); vm.downloadTab = DownloadTab.TASKS },
                modifier = Modifier.align(Alignment.End)) { Text("重试全部失败任务") }
        }
        if (tab == DownloadTab.DELETED) {
            HistoryRecords(vm, VideoStatus.DELETED)
        } else if (tab == DownloadTab.COMPLETED) {
            if (completed.isNotEmpty()) TextButton(onClick = onBrowseDownloads, modifier = Modifier.align(Alignment.End)) {
                Text("在本地批量推送到 NAS")
            }
            val byUri = remember(vm.localItems) { vm.localItems.associateBy { it.uri } }
            val listState = rememberLazyListState()
            val focus = vm.downloadFocus
            val focused = rememberDownloadHighlight(focus, completed.indexOfFirst { it.id == focus }, listState) {
                vm.downloadFocus = null
            }
            if (completed.isEmpty()) EmptyPanel(Icons.Rounded.DownloadDone, "还没有已完成的下载", "保存成功后可在这里直接播放。")
            LazyColumn(state = listState, contentPadding = gridPadding, verticalArrangement = gridGap) {
                items(completed, key = { it.id }) { record ->
                    val local = byUri[record.filePath]
                    Row(Modifier.animateItem().fillMaxWidth().clip(posterShape).background(if (focused == record.id) Accent.copy(alpha = .15f) else Surface).clickable {
                        if (local != null) play(local) else if (vm.localLoading) vm.showToast("正在检查本地文件")
                        else vm.showToast("文件已移除或无权读取，请检查文件夹授权")
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        VideoPoster(local?.coverPath ?: record.thumbnail, Modifier.size(54.dp, 68.dp).clip(posterShape))
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(record.title.ifBlank { record.id }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(local?.let { folderName(it.folder) } ?: if (vm.localLoading) "正在检查…" else "文件不可用",
                                color = TextTertiary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (local != null) ToolButton(AppIcons.Play, "播放", Accent) { play(local) }
                        ToolButton(AppIcons.Close, "移除下载记录", TextTertiary) { remove = record }
                    }
                }
            }
        } else key(tab) {
            val rows = if (tab == DownloadTab.TASKS) pending else failed
            if (rows.isEmpty()) EmptyPanel(AppIcons.Download, if (tab == DownloadTab.TASKS) "暂无手机下载任务" else "暂无失败任务",
                "保存位置 · ${folderName(vm.folders.destination)}", "下载设置", { settings = true })
            LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
                items(rows, key = { it.token }) { task -> DownloadRow(vm, task, { detail = task }, { cancel = task }, Modifier.animateItem()) }
            }
        }
    }
    remove?.let { record -> RemoveRecordDialog(vm, record) { remove = null } }
    detail?.let { task ->
        val info = queue.info(task)
        AlertDialog(onDismissRequest = { detail = null }, title = { Text("下载详情") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(task.item.title.ifBlank { task.id }, style = MaterialTheme.typography.titleMedium)
                Text("进度 ${info.percent}% · ${FormatUtils.fmtFileSize(info.downloadedBytes).ifBlank { "0 B" }} / ${FormatUtils.fmtFileSize(info.totalBytes).ifBlank { "未知大小" }}")
                Text("保存到 ${folderName(task.folder)}", color = TextSecondary)
                if (task.failure.isNotBlank()) Text(task.failure, color = Error)
            } },
            confirmButton = { TextButton(onClick = { detail = null }) { Text("关闭") } })
    }
    cancel?.let { task ->
        AlertDialog(onDismissRequest = { cancel = null }, title = { Text("取消下载？") },
            text = { Text("将丢弃此任务已下载的分片，不影响其他视频。") },
            confirmButton = { TextButton(onClick = { queue.cancel(task.id); cancel = null }) { Text("取消下载", color = Error) } },
            dismissButton = { TextButton(onClick = { cancel = null }) { Text("保留任务") } })
    }
    if (settings) FolderSheet(vm, downloadSettings = true) { settings = false }
}

@Composable
private fun DownloadProgress(percent: Int) {
    LinearProgressIndicator(progress = { percent.coerceIn(0, 100) / 100f },
        modifier = Modifier.fillMaxWidth().height(3.dp), color = Success, trackColor = Fill,
        gapSize = 0.dp, drawStopIndicator = {})
}

@Composable
private fun DownloadRow(vm: WaterfallViewModel, task: DownloadTask, onPosterClick: () -> Unit, cancel: () -> Unit,
                        modifier: Modifier = Modifier) {
    val queue = vm.downloads
    val info = queue.info(task)
    val active = queue.running(task.id)
    val status = when {
        task.failure.isNotEmpty() -> task.failure
        task.paused -> "已暂停"
        !queue.online -> if (vm.center.wifiOnly) "等待 Wi-Fi" else "等待网络"
        !active -> "等待下载"
        info.percent >= 99 -> "即将完成"
        else -> FormatUtils.fmtFileSize(info.bytesPerSec).ifBlank { "0 B" } + "/s"
    }
    Column(modifier.fillMaxWidth().background(Surface, posterShape).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VideoPoster(task.item.thumbnail, Modifier.size(54.dp, 68.dp).clip(posterShape)
                .clickable(role = Role.Button, onClickLabel = "查看下载详情", onClick = onPosterClick))
            Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(task.item.title.ifBlank { task.id }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(FormatUtils.fmtFileSize(info.downloadedBytes).ifBlank { "0 B" } + " / " +
                    FormatUtils.fmtFileSize(info.totalBytes).ifBlank { "未知大小" } + "   ${info.percent}%",
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                DownloadProgress(info.percent)
                Text(folderName(task.folder), color = TextTertiary, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = if (task.failure.isBlank()) TextSecondary else Error)
            if (!active && task.queued) TextButton(onClick = { queue.prioritize(task.id) }) { Text("优先") }
            TextButton(onClick = {
                if (task.queued) queue.pause(task.id) else {
                    queue.resume(task.id)
                    if (task.failure.isNotBlank()) vm.downloadTab = DownloadTab.TASKS
                }
            }) {
                Text(if (task.queued) "暂停" else if (task.paused) "继续" else "重试")
            }
            ToolButton(AppIcons.Close, "取消下载", TextTertiary, action = cancel)
        }
    }
}

internal val downloadDestinations = listOf("手机下载", "NAS 下载任务")

@Composable
internal fun rememberDownloadHighlight(id: String?, index: Int, state: LazyListState, onLocated: () -> Unit): String? {
    var highlighted by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, index, state) {
        if (id != null && index >= 0) {
            state.scrollToItem(index)
            highlighted = id
            onLocated()
        }
    }
    LaunchedEffect(highlighted) {
        if (highlighted != null) {
            delay(3_000)
            highlighted = null
        }
    }
    return highlighted
}

@Composable
internal fun FolderSheet(vm: WaterfallViewModel, downloadSettings: Boolean, dismiss: () -> Unit) {
    val folders = vm.folders
    var removing by remember { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addFolder(uri, downloadSettings)
    }
    val groups = remember(vm.localItems) {
        vm.localItems.groupBy { it.folder }.mapValues { (_, items) ->
            val total = FormatUtils.fmtFileSize(items.sumOf { it.sizeBytes.coerceAtLeast(0L) })
            "${items.size} 个" + if (total.isBlank()) "" else " · $total"
        }
    }
    ActionSheet(if (downloadSettings) "下载设置" else "本地文件夹", dismiss) {
        if (downloadSettings) {
            val center = vm.center
            SettingSwitch(Icons.Rounded.Wifi, "仅 Wi-Fi 下载", center.wifiOnly) { center.configure(wifi = it) }
        } else ActionRow(Icons.Rounded.VideoLibrary, "全部视频", detail = "${vm.localItems.size} 个") { vm.filterFolder(null); dismiss() }
        Text(if (downloadSettings) "保存位置 · 仅对新任务生效" else "仅扫描所选文件夹内的视频，不含子目录",
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        (listOf("") + folders.trees).forEach { key ->
            val selected = if (downloadSettings) key == folders.destination else key == vm.localFolder
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ActionRow(if (selected) Icons.Rounded.Check else Icons.Rounded.Folder, folderName(key),
                        if (selected) ActionInk else TextPrimary, if (key in vm.unavailableFolders) "需授权" else groups[key] ?: "0 个") {
                        if (downloadSettings) runCatching { folders.choose(key) }.onFailure { vm.showToast("请重新选择此目录以授予写入权限") }
                        else { vm.filterFolder(key); dismiss() }
                    }
                }
                if (!downloadSettings && key.isNotEmpty()) ToolButton(Icons.Rounded.RemoveCircleOutline, "移除文件夹") { removing = key }
            }
        }
        ActionRow(Icons.Rounded.CreateNewFolder, if (downloadSettings) "选择其他保存目录" else "添加或重新授权文件夹", ActionInk) { picker.launch(null) }
        if (downloadSettings) {
            ActionRow(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, "高级下载选项",
                detail = if (advanced) "收起" else "并发与重试") { advanced = !advanced }
            if (advanced) DownloadAdvancedOptions(vm)
        }
    }
    removing?.let { key ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("移除文件夹？") },
            text = { Text("仅停止访问「${folderName(key)}」，不删除文件。若它是保存目录，新下载会改用默认目录。") },
            confirmButton = { TextButton(onClick = { vm.removeFolder(key); removing = null }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
}

@Composable
private fun DownloadAdvancedOptions(vm: WaterfallViewModel) {
    val center = vm.center
    val queue = center.queue
    @Composable fun choices(title: String, range: IntRange, value: Int, select: (Int) -> Unit) {
        Text(title, modifier = Modifier.padding(start = 20.dp, top = 8.dp), color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium)
        LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(range.toList()) { n -> FilterChipPill(if (n == 0) "不重试" else n.toString(), n == value) { select(n) } }
        }
    }
    choices("同时下载任务数", 1..4, queue.concurrency) { center.configure(limit = it) }
    choices("网络失败自动重试次数", 0..3, queue.retries) { center.configure(retries = it) }
}

@Composable
internal fun DuplicatesScreen(vm: WaterfallViewModel, back: () -> Unit, play: (LocalMediaItem) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var result by remember { mutableStateOf<DuplicateScan?>(null) }
    var progress by remember { mutableStateOf("") }
    var scan by remember { mutableIntStateOf(0) }
    var remove by remember { mutableStateOf<LocalMediaItem?>(null) }
    val videos = vm.localItems
    LaunchedEffect(scan, videos, vm.localLoading) {
        result = null
        progress = ""
        if (!vm.localLoading) result = withContext(Dispatchers.IO) {
            findDuplicates(videos, { resolver.openInputStream(Uri.parse(it)) }) { done, total -> progress = "$done / $total" }
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        SubpageHeader("重复视频检测", back)
        val data = result
        if (data == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("正在比对同大小文件的完整内容  $progress", Modifier.padding(pageGutter), color = TextSecondary)
        } else {
            val space = data.groups.sumOf { it.first().sizeBytes * (it.size - 1) }
            val summary = "扫描 ${videos.size} 个文件 · 跳过 ${data.skipped} 个 · ${data.groups.size} 组重复"
            if (data.groups.isEmpty()) EmptyPanel(Icons.Rounded.DoneAll, "未发现重复视频", summary, "重新检测", { scan++ })
            else LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
                item { Text("$summary\n最多可节省 ${FormatUtils.fmtFileSize(space)} · 不会自动删除", color = TextSecondary) }
                data.groups.forEachIndexed { index, group ->
                    item { Text("第 ${index + 1} 组 · 每个 ${FormatUtils.fmtFileSize(group.first().sizeBytes)}", color = ActionInk) }
                    items(group, key = { it.uri }) { item ->
                        Row(Modifier.fillMaxWidth().clip(posterShape).background(Surface).clickable { play(item) }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            VideoPoster(item.coverPath ?: vm.localThumbOverrides[item.uri].orEmpty(), Modifier.size(54.dp).clip(posterShape))
                            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                Text(item.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(folderName(item.folder), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
                            }
                            ToolButton(Icons.Rounded.DeleteOutline, "删除此文件", Error, enabled = !vm.deleting) { remove = item }
                        }
                    }
                }
            }
        }
    }
    remove?.let { item ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除此副本？") },
            text = { Text("${folderName(item.folder)} / ${item.displayName}\n将从设备删除此文件，无法撤销。") },
            confirmButton = { TextButton(onClick = { vm.deleteLocalItems(listOf(item)); remove = null }) { Text("删除", color = Error) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}
