package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun NasRemoteDownloadScreen(client: NasDownloadClient, showPhone: () -> Unit, play: (VideoEntry) -> Unit,
                                     focus: String?, onLocated: () -> Unit) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var settings by remember { mutableStateOf(false) }
    LaunchedEffect(client.connectionVersion, lifecycle) {
        if (client.address.isBlank()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                client.refresh()
                delay(if (client.error.isBlank() && client.tasks.any { it.status in setOf("pending", "running") }) 3_000 else 12_000)
            }
        }
    }
    TabPage {
        PageHeader("NAS 下载任务") {
            if (client.address.isNotBlank()) ToolButton(Icons.Rounded.Refresh, "刷新 NAS 下载", enabled = !client.loading) {
                scope.launch { client.refresh() }
            }
            ToolButton(Icons.Rounded.Settings, "NAS 下载连接设置") { settings = true }
        }
        SectionTabs(downloadDestinations, 1) { if (it == 0) showPhone() }
        if (client.address.isBlank()) {
            EmptyPanel(Icons.Rounded.CloudDownload, "连接 NAS 下载服务", "下载在 NAS 上运行，不占手机存储。", "连接设置", { settings = true })
        } else {
            if (client.error.isNotBlank()) ActionRow(Icons.Rounded.Settings, client.error, Error, "连接设置") { settings = true }
            if (client.loading && client.tasks.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (client.tasks.isEmpty() && client.error.isBlank() && !client.loading) {
                EmptyPanel(Icons.Rounded.CloudDownload, "暂无 NAS 下载任务", "在 Pektino 视频的更多菜单中选择「下载到 NAS」。")
            }
            val listState = rememberLazyListState()
            val focused = rememberDownloadHighlight(focus, client.tasks.indexOfFirst { it.id == focus }, listState, onLocated)
            LazyColumn(state = listState, contentPadding = gridPadding, verticalArrangement = gridGap) {
                items(client.tasks, key = { it.id }) { task ->
                    Card {
                        Row(
                            Modifier.fillMaxWidth().background(if (focused == task.id) Accent.copy(alpha = .15f) else Color.Transparent).padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(task.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                Text(task.label, color = if (task.status == "failed") Error else TextSecondary,
                                    style = MaterialTheme.typography.bodySmall)
                                if (task.error.isNotBlank()) Text(task.error, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                            }
                            if (task.playable) ToolButton(Icons.Rounded.PlayArrow, "播放 NAS 上的文件", Accent) { client.video(task)?.let(play) }
                        }
                    }
                }
            }
        }
    }
    if (settings) NasRemoteSettings(client) { settings = false }
}

@Composable
private fun NasRemoteSettings(client: NasDownloadClient, close: () -> Unit) {
    var address by remember { mutableStateOf(client.address) }
    var token by remember { mutableStateOf("") }
    var preferred by remember { mutableStateOf(client.preferred) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text("连接 NAS 下载服务") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(address, { address = it.take(300); error = "" }, Modifier.fillMaxWidth(),
                    label = { Text("服务地址") }, placeholder = { Text("192.168.1.10:2617") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), singleLine = true, enabled = !saving)
                OutlinedTextField(token, { token = it.take(512); error = "" }, Modifier.fillMaxWidth(),
                    label = { Text("访问密钥") }, singleLine = true, enabled = !saving,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Text(if (client.address.isBlank()) "使用容器配置的 Xtok 密钥。HTTP 仅用于可信局域网。" else "地址不变时，密钥留空可保留原配置。",
                    style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("支持的视频默认下载到 NAS", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(preferred, { preferred = it }, enabled = !saving)
                }
                if (error.isNotBlank()) Text(error, color = Error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && address.isNotBlank(), onClick = {
                saving = true
                error = ""
                scope.launch {
                    try {
                        client.configure(address, token, preferred)
                        close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = client.userMessage(e)
                    } finally { saving = false }
                }
            }) { Text(if (saving) "正在测试…" else "测试并保存") }
        },
        dismissButton = { TextButton(close, enabled = !saving) { Text("取消") } },
    )
}
