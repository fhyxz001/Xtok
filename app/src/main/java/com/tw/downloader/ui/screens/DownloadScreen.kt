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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.data.download.DownloadTask
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadShortcut(vm: WaterfallViewModel, open: () -> Unit) {
    val queue = vm.downloads
    val queued = queue.tasks.count { it.queued }
    val failed = queue.tasks.count { it.failure.isNotBlank() }
    val summary = when {
        queue.error.isNotBlank() -> "查看异常"
        queued > 0 -> "$queued 个任务 · ${queue.percent}%  ${FormatUtils.fmtFileSize(queue.speed).let { if (it.isNotBlank()) "$it/s" else "" }}"
        failed > 0 -> "$failed 个失败 · 点击重试"
        queue.tasks.isNotEmpty() -> "${queue.tasks.size} 个已暂停"
        else -> "已完成 ${vm.completedDownloads.size}"
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = pageGutter).clip(posterShape).background(Surface)) {
        ActionRow(Icons.Rounded.Downloading, "下载中心", Accent, summary, open)
        if (queued > 0) LinearProgressIndicator({ queue.percent / 100f }, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun DownloadScreen(vm: WaterfallViewModel, back: () -> Unit, play: (LocalMediaItem) -> Unit) {
    val queue = vm.downloads
    val tasks = queue.tasks
    val failed = tasks.filter { it.failure.isNotEmpty() }
    val pending = tasks.filter { it.failure.isEmpty() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var settings by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf<DownloadTask?>(null) }
    LaunchedEffect(Unit) { vm.refreshHistoryState(); vm.loadLocalVideos() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SubpageHeader("下载中心", back) }
            ToolButton(Icons.Rounded.Settings, "下载设置") { settings = true }
        }
        SectionTabs(listOf("下载中 ${pending.size}", "已完成 ${vm.completedDownloads.size}", "失败 ${failed.size}"), tab) { tab = it }
        if (queue.error.isNotBlank()) ActionRow(Icons.Rounded.Refresh, queue.error, Error, "重试") { queue.restore() }
        if (tab == 0) {
            Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                Text("${queue.activeCount} 个正在下载", Modifier.weight(1f), color = TextSecondary)
                TextButton(onClick = { queue.pause() }, enabled = queue.pending) { Text("全部暂停") }
                TextButton(onClick = { queue.resume() }, enabled = pending.any { it.paused }) { Text("全部开始") }
            }
        } else if (tab == 2 && failed.isNotEmpty()) {
            TextButton(onClick = { queue.retryFailed() }, modifier = Modifier.align(Alignment.End)) { Text("重试全部失败任务") }
        }
        if (tab == 1) {
            val byUri = remember(vm.localItems) { vm.localItems.associateBy { it.uri } }
            if (vm.completedDownloads.isEmpty()) EmptyPanel(Icons.Rounded.DownloadDone, "还没有已完成的下载", "保存成功后可在这里直接播放。")
            LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
                items(vm.completedDownloads, key = { it.id }) { record ->
                    val local = byUri[record.filePath]
                    Row(Modifier.fillMaxWidth().clip(posterShape).background(Surface).clickable {
                        if (local == null) vm.showToast("文件已移除或无权读取，请检查文件夹授权") else play(local)
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        VideoPoster(local?.coverPath ?: record.thumbnail, Modifier.size(54.dp, 68.dp).clip(posterShape))
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(record.title.ifBlank { record.id }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(local?.let { folderName(it.folder) } ?: if (vm.localLoading) "正在检查…" else "文件不可用",
                                color = TextTertiary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (local != null) ToolButton(Icons.Rounded.PlayArrow, "播放", Accent) { play(local) }
                    }
                }
            }
        } else {
            val rows = if (tab == 0) pending else failed
            if (rows.isEmpty()) EmptyPanel(Icons.Rounded.Download, if (tab == 0) "暂无下载任务" else "暂无失败任务",
                "保存位置 · ${folderName(vm.folders.destination)}", "下载设置", { settings = true })
            LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
                items(rows, key = { it.token }) { task -> DownloadRow(vm, task) { cancel = task } }
            }
        }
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
private fun DownloadRow(vm: WaterfallViewModel, task: DownloadTask, cancel: () -> Unit) {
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
    Column(Modifier.fillMaxWidth().background(Surface, posterShape).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VideoPoster(task.item.thumbnail, Modifier.size(54.dp, 68.dp).clip(posterShape))
            Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(task.item.title.ifBlank { task.id }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(FormatUtils.fmtFileSize(info.downloadedBytes).ifBlank { "0 B" } + " / " +
                    FormatUtils.fmtFileSize(info.totalBytes).ifBlank { "未知大小" } + "   ${info.percent}%",
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                LinearProgressIndicator({ info.percent / 100f }, Modifier.fillMaxWidth())
                Text(folderName(task.folder), color = TextTertiary, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = if (task.failure.isBlank()) TextSecondary else Error)
            if (!active && task.queued) TextButton(onClick = { queue.prioritize(task.id) }) { Text("优先") }
            TextButton(onClick = { if (task.queued) queue.pause(task.id) else queue.resume(task.id) }) {
                Text(if (task.queued) "暂停" else if (task.paused) "继续" else "重试")
            }
            ToolButton(Icons.Rounded.Close, "取消下载", TextTertiary, action = cancel)
        }
    }
}

@Composable
internal fun FolderSheet(vm: WaterfallViewModel, downloadSettings: Boolean, dismiss: () -> Unit) {
    val folders = vm.folders
    var removing by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addFolder(uri, downloadSettings)
    }
    val groups = remember(vm.localItems) { vm.localItems.groupingBy { it.folder }.eachCount() }
    ActionSheet(if (downloadSettings) "下载设置" else "本地文件夹", dismiss) {
        if (downloadSettings) {
            val center = vm.center
            val queue = center.queue
            ActionRow(Icons.Rounded.Wifi, "仅 Wi-Fi 下载", detail = if (center.wifiOnly) "开启" else "关闭") {
                center.configure(wifi = !center.wifiOnly)
            }
            ActionRow(Icons.Rounded.Downloading, "同时下载任务数", detail = "${queue.concurrency} 个") {
                center.configure(limit = queue.concurrency % 4 + 1)
            }
            ActionRow(Icons.Rounded.Refresh, "网络失败自动重试", detail = "${queue.retries} 次") {
                center.configure(retries = (queue.retries + 1) % 4)
            }
        } else ActionRow(Icons.Rounded.VideoLibrary, "全部视频", detail = "${vm.localItems.size} 个") { vm.filterFolder(null); dismiss() }
        Text(if (downloadSettings) "保存位置 · 仅对新任务生效" else "仅扫描所选文件夹内的视频，不含子目录",
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        (listOf("") + folders.trees).forEach { key ->
            val selected = if (downloadSettings) key == folders.destination else key == vm.localFolder
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ActionRow(if (selected) Icons.Rounded.Check else Icons.Rounded.Folder, folderName(key),
                        if (selected) Accent else TextPrimary, if (key in vm.unavailableFolders) "需授权" else "${groups[key] ?: 0} 个") {
                        if (downloadSettings) runCatching { folders.choose(key) }.onFailure { vm.showToast("请重新选择此目录以授予写入权限") }
                        else { vm.filterFolder(key); dismiss() }
                    }
                }
                if (!downloadSettings && key.isNotEmpty()) ToolButton(Icons.Rounded.RemoveCircleOutline, "移除文件夹") { removing = key }
            }
        }
        ActionRow(Icons.Rounded.CreateNewFolder, if (downloadSettings) "选择其他保存目录" else "添加或重新授权文件夹", Accent) { picker.launch(null) }
    }
    removing?.let { key ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("移除文件夹？") },
            text = { Text("仅停止访问「${folderName(key)}」，不删除文件。若它是保存目录，新下载会改用默认目录。") },
            confirmButton = { TextButton(onClick = { vm.removeFolder(key); removing = null }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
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
                    item { Text("第 ${index + 1} 组 · 每个 ${FormatUtils.fmtFileSize(group.first().sizeBytes)}", color = Accent) }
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
