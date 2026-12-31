package com.tw.downloader.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.NasViewModel

@Composable
internal fun NasUploadScreen(
    vm: NasViewModel,
    videos: List<LocalMediaItem>,
    onBack: () -> Unit,
    onAddConnection: () -> Unit,
    onEditConnection: (NasConnection) -> Unit,
    onStarted: () -> Unit,
) {
    val connection = vm.connection
    val directory = vm.currentPath
    val media = vm.media
    val ready = connection?.supportsUpload == true && !connection.needsPassword &&
        !vm.loading && vm.error.isEmpty() && media.ready && !media.busy
    var confirm by remember(connection, directory, videos) { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.ensureLoaded() }
    BackHandler { if (videos.isNotEmpty() && directory.isNotEmpty()) vm.goUp() else onBack() }

    Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SubpageHeader("选择 NAS 目录", onBack) }
            if (videos.isNotEmpty() && !vm.readingConfig && !vm.configError) {
                if (connection != null) ToolButton(AppIcons.Settings, "编辑连接") { onEditConnection(connection) }
                ToolButton(AppIcons.Add, "添加连接", Accent, action = onAddConnection)
            }
        }
        when {
            videos.isEmpty() -> EmptyPanel(Icons.Rounded.VideoLibrary, "没有待推送的视频", "返回本地重新选择视频。", "返回", onBack)
            vm.configError -> EmptyPanel(Icons.Rounded.Lock, "无法读取 NAS 配置", "请解锁设备后重试。", "重试", vm::loadConnections)
            vm.readingConfig -> GridLoading()
            connection == null -> EmptyPanel(Icons.Rounded.Dns, "还没有 NAS 连接", "添加支持写入的 WebDAV 或 SMB 连接。", "添加连接", onAddConnection)
            else -> {
                if (vm.connections.size > 1) {
                    FilterTabs(vm.connections.map { it.name }, vm.connections.indexOf(connection)) { vm.selectConnection(vm.connections[it].id) }
                }
                val destination = "${connection.name} /$directory"
                val folders = vm.entries.filter { it.isDirectory }
                LazyColumn(Modifier.weight(1f)) {
                    item {
                        Text(destination, style = MaterialTheme.typography.titleMedium, color = TextPrimary,
                            modifier = Modifier.padding(horizontal = pageGutter, vertical = 12.dp), maxLines = 3,
                            overflow = TextOverflow.Ellipsis)
                    }
                    if (directory.isNotEmpty()) item { ActionRow(Icons.Rounded.ArrowUpward, "上一级", onClick = vm::goUp) }
                    when {
                        !connection.supportsUpload -> item {
                            Text("OpenList 不支持直接上传，请切换或添加 WebDAV / SMB 连接。", color = TextSecondary,
                                modifier = Modifier.padding(horizontal = pageGutter, vertical = 10.dp))
                        }
                        connection.needsPassword -> item {
                            ActionRow(Icons.Rounded.Lock, "请重新输入此连接的密码") { onEditConnection(connection) }
                        }
                        vm.loading -> item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                        vm.error.isNotEmpty() -> item { ActionRow(AppIcons.Refresh, vm.error, Error, "重试", vm::refresh) }
                        folders.isEmpty() -> item {
                            Text("当前目录没有子文件夹。", color = TextSecondary, modifier = Modifier.padding(pageGutter))
                        }
                        else -> items(folders, key = { it.path }) { folder ->
                            ActionRow(Icons.Rounded.Folder, folder.name) { vm.enterDirectory(folder.path) }
                        }
                    }
                }
                if (media.busy || !media.ready) {
                    Text(if (media.busy) "NAS 正在处理其他任务，请稍候。" else media.result.ifEmpty { "正在加载 NAS 媒体库…" },
                        color = TextSecondary, modifier = Modifier.padding(horizontal = pageGutter))
                }
                Button(onClick = { confirm = true }, enabled = ready, shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = pageGutter, vertical = 12.dp)) {
                    Text("推送 ${videos.size} 个视频到此目录")
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("推送到 NAS？") },
                    text = { Text("将 ${videos.size} 个视频复制到 $destination。手机上的原文件会保留，不会覆盖 NAS 上的同名文件。") },
                    confirmButton = {
                        TextButton(enabled = ready, onClick = {
                            confirm = false
                            val started = media.upload(connection, directory, videos.map { Uri.parse(it.uri) }) {
                                if (vm.connection == connection && vm.currentPath == directory) vm.refresh()
                            }
                            if (started) onStarted()
                        }) { Text("开始推送") }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
                )
            }
        }
    }
}
