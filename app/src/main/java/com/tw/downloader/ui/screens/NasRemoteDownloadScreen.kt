package com.tw.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasDownloadTask
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class NasTaskFilter(val label: String) {
    ALL("全部"), ACTIVE("进行中"), DONE("已完成"), FAILED("失败");

    fun accepts(task: NasDownloadTask) = when (this) {
        ALL -> true
        ACTIVE -> task.active
        DONE -> task.status == "success"
        FAILED -> task.status == "failed" || task.status == "canceled"
    }
}

@Composable
internal fun NasRemoteDownloadScreen(vm: WaterfallViewModel, showPhone: () -> Unit, play: (VideoEntry) -> Unit,
                                     focus: String?, onLocated: () -> Unit) {
    val client = vm.nasDownloads
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var filter by rememberSaveable { mutableStateOf(NasTaskFilter.ALL) }
    var clearing by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf<NasDownloadTask?>(null) }
    LaunchedEffect(client.connectionVersion, lifecycle) {
        if (!client.connected) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                client.refresh()
                if (client.error.isNotEmpty()) { delay(12_000); continue }
                // Nothing to watch: stay quiet until a new task appears or the user refreshes.
                snapshotFlow { client.active }.first { it }
                delay(1_500)
            }
        }
    }
    // A video that just finished is on the NAS from now on, without another lookup.
    LaunchedEffect(client.tasks) {
        client.tasks.forEach { if (it.status == "success" && !vm.nasMedia.has(it.id)) vm.nasMedia.saved(it.id, it.mediaKey) }
    }
    fun send(action: suspend () -> Unit) {
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e } catch (e: Exception) { vm.showToast(client.userMessage(e)) }
        }
    }

    if (clearing) AlertDialog(onDismissRequest = { clearing = false }, title = { Text("清除已结束的任务？") },
        text = { Text("只清除完成、失败和已取消的记录，NAS 上的视频不会删除。") },
        confirmButton = { TextButton(onClick = { clearing = false; send { client.clearFinished() } }) { Text("清除") } },
        dismissButton = { TextButton(onClick = { clearing = false }) { Text("取消", color = TextSecondary) } })
    cancelling?.let { task ->
        AlertDialog(onDismissRequest = { cancelling = null }, title = { Text("取消下载？") },
            text = { Text("NAS 会停止下载「${task.title.ifBlank { task.id }.take(40)}」并删除未完成的部分。") },
            confirmButton = { TextButton(onClick = { cancelling = null; send { client.cancel(task.id) } }) { Text("取消下载", color = Error) } },
            dismissButton = { TextButton(onClick = { cancelling = null }) { Text("继续下载", color = TextSecondary) } })
    }

    TabPage {
        PageHeader("下载中心") {
            if (client.connected) ToolButton(AppIcons.Refresh, "刷新 NAS 下载", enabled = !client.loading) { scope.launch { client.refresh() } }
            ToolButton(AppIcons.Settings, "我的 NAS") { vm.openNasSetup = true }
        }
        SectionTabs(downloadDestinations, 1) { if (it == 0) showPhone() }
        if (!client.connected) {
            EmptyPanel(Icons.Rounded.CloudDownload, "连接你的 NAS", "填一次 NAS 的 IP，视频就能直接下载到 NAS，不占手机空间。", "开始连接", { vm.openNasSetup = true })
            return@TabPage
        }
        if (client.rejected) ActionRow(Icons.Rounded.LinkOff, "这台手机的配对已失效", Error, "重新配对") { vm.openNasSetup = true }
        else if (client.error.isNotBlank()) ActionRow(Icons.Rounded.CloudOff, client.error, Error, "重试") { scope.launch { client.refresh() } }

        val counts = remember(client.tasks, client.activeCount) {
            NasTaskFilter.entries.map { choice ->
                if (choice == NasTaskFilter.ACTIVE) client.activeCount else client.tasks.count(choice::accepts)
            }
        }
        FilterTabs(NasTaskFilter.entries.mapIndexed { index, choice -> if (counts[index] == 0) choice.label else "${choice.label} ${counts[index]}" },
            filter.ordinal) { filter = NasTaskFilter.entries[it] }
        val finished = client.tasks.any { !it.active }
        AnimatedVisibility(client.active || (finished && client.has("delete"))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = pageGutter, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val speed = client.tasks.sumOf { it.speed }
                Text(if (client.active) "${counts[NasTaskFilter.ACTIVE.ordinal]} 个进行中" + speedText(speed) else "没有进行中的任务",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                if (finished && client.has("delete")) TextButton(onClick = { clearing = true }, enabled = client.working.isEmpty()) { Text("清除已结束") }
            }
        }
        if (client.loading && client.tasks.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent, trackColor = Fill)
        val rows = client.tasks.filter(filter::accepts)
        if (rows.isEmpty() && client.error.isBlank() && !client.loading) {
            EmptyPanel(Icons.Rounded.CloudDownload, if (filter == NasTaskFilter.ALL) "还没有 NAS 下载任务" else "没有${filter.label}的任务",
                "在视频的更多菜单里点「下载到 NAS」，或在喜欢、历史和发现页批量推送。")
        }
        val listState = rememberLazyListState()
        LaunchedEffect(focus) { if (focus != null) filter = NasTaskFilter.ALL }
        val focused = rememberDownloadHighlight(focus, rows.indexOfFirst { it.id == focus }, listState, onLocated)
        LazyColumn(state = listState, contentPadding = gridPadding, verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
            items(rows, key = { it.id }) { task ->
                NasTaskRow(client, task, focused == task.id, Modifier.animateItem(),
                    onPlay = { client.video(task)?.let(play) ?: vm.showToast("NAS 上的文件不可用") },
                    onCancel = { cancelling = task }, onRetry = { send { client.retry(task.id) } }, onForget = { send { client.forget(task.id) } })
            }
        }
    }
}

private fun speedText(bytes: Long) = FormatUtils.fmtFileSize(bytes).let { if (it.isBlank()) "" else " · $it/s" }

@Composable
private fun NasTaskRow(client: NasDownloadClient, task: NasDownloadTask, focused: Boolean, modifier: Modifier,
                       onPlay: () -> Unit, onCancel: () -> Unit, onRetry: () -> Unit, onForget: () -> Unit) {
    val busy = task.id in client.working
    val fill by animateColorAsState(if (focused) Accent.copy(.15f) else Surface, tween(260), label = "task highlight")
    val tint by animateColorAsState(when (task.status) {
        "success" -> Success
        "failed" -> Error
        else -> TextSecondary
    }, tween(260), label = "task state")
    val poster = remember(client.connectionVersion, task) { client.cover(task) }
    Column(modifier.fillMaxWidth().background(fill, posterShape).animateContentSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(54.dp, 68.dp).clip(posterShape).clickable(enabled = task.playable, onClickLabel = "播放", onClick = onPlay),
                contentAlignment = Alignment.Center) {
                VideoPoster(poster, Modifier.matchParentSize())
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(task.title.ifBlank { task.id }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                val size = task.size ?: task.total
                val detail = listOf(
                    task.label,
                    if (task.status == "running" && task.received > 0) FormatUtils.fmtFileSize(task.received) +
                        (size?.let { " / " + FormatUtils.fmtFileSize(it) } ?: "") else size?.let(FormatUtils::fmtFileSize).orEmpty(),
                    if (task.status == "running") speedText(task.speed).removePrefix(" · ") else "",
                ).filter { it.isNotBlank() }.joinToString(" · ")
                Text(detail, style = MaterialTheme.typography.bodySmall, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (task.error.isNotBlank()) Text(task.error, style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            when {
                busy -> Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Accent, strokeWidth = 2.dp)
                }
                task.playable -> ToolButton(AppIcons.Play, "播放 NAS 上的文件", Accent, action = onPlay)
                task.active && client.has("cancel") -> ToolButton(AppIcons.Close, "取消下载", TextTertiary, action = onCancel)
                !task.active && task.status != "success" && client.has("retry") -> ToolButton(AppIcons.Refresh, "重试", Accent, action = onRetry)
            }
            if (!busy && !task.active && client.has("delete")) ToolButton(AppIcons.Close, "移除这条记录", TextTertiary, action = onForget)
        }
        AnimatedVisibility(task.active) {
            val fraction = task.fraction
            // Polling arrives in steps; the bar glides between them.
            val progress by animateFloatAsState(fraction ?: 0f, tween(1_300), label = "task progress")
            Box(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                when {
                    task.status == "pending" -> LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = Accent, trackColor = Fill, gapSize = 0.dp, drawStopIndicator = {})
                    fraction == null -> LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = Accent, trackColor = Fill)
                    else -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = Accent, trackColor = Fill, gapSize = 0.dp, drawStopIndicator = {})
                }
            }
        }
    }
}
