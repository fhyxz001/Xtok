package com.tw.downloader.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.tw.downloader.TwApp
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun StorageOptions(vm: WaterfallViewModel, open: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as TwApp
    val settings = app.personal
    var backup by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    var cacheSize by remember { mutableStateOf("计算中…") }
    LaunchedEffect(open, vm.clearingCache) {
        if (open) cacheSize = if (vm.clearingCache) "清理中…" else withContext(Dispatchers.IO) {
            FormatUtils.fmtFileSize(context.cacheDir.walkTopDown()
                .filter(File::isFile).sumOf(File::length)).ifBlank { "0 B" }
        }
    }
    var pending by remember { mutableStateOf<AppBackup?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun perform(error: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        vm.viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { vm.showToast(error) }
            finally { busy = false }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) perform("备份失败，请检查文件权限和空间（最大 16 MB）") {
            exportBackup(app, vm, uri)
            vm.showToast("备份已导出")
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform("备份文件不可读、版本不支持或内容无效") { pending = readBackup(app, uri) }
    }
    if (open) ActionSheet("存储与备份", onClose) {
        ActionRow(Icons.Rounded.CleaningServices, "清除缓存", detail = cacheSize) {
            if (!vm.clearingCache) { onClose(); clear = true }
        }
        ActionRow(Icons.Rounded.Backup, "数据备份与恢复", detail = if (busy) "处理中…" else "") {
            if (!busy) { onClose(); backup = true }
        }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("清除缓存？") },
        text = { Text("清理视频和图片缓存，保留已下载的视频、喜欢记录和自定义封面。") },
        confirmButton = { TextButton({ vm.clearAppCache(); clear = false }) { Text("清除", color = Error) } },
        dismissButton = { TextButton({ clear = false }) { Text("取消") } },
    )
    if (backup) ActionSheet("数据备份与恢复", { backup = false }) {
        Text("明文文件包含喜欢、历史合集数据、书签、搜索记录、最近播放进度、主题和播放器设置，可能含视频链接及文件名。无痕时不导出搜索和播放记录。请妥善保管，仅导入可信备份。",
            Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Text("不包含视频文件、NAS 连接、密码、代理、应用锁或推荐偏好。仅恢复能匹配本机已有连接的 NAS 条目。",
            Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
        ActionRow(Icons.Rounded.UploadFile, "导出备份") { backup = false; export.launch("Xtok-backup.json") }
        ActionRow(Icons.Rounded.Restore, "选择备份恢复") { backup = false; restore.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
    }
    pending?.let { data ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("确认合并备份？") },
            text = { Text("${data.library.albums.size} 个历史合集、${data.likes.size} 个喜欢、${data.library.marks.values.sumOf { it.size }} 个书签。保留本机已有记录，恢复备份中的主题和播放器设置。") },
            confirmButton = { TextButton({
                pending = null
                perform("未能全部恢复，已写入的记录会保留，可重新合并") {
                    val history = vm.playbackHistory
                    app.library.merge(if (history.incognito) data.library.copy(recent = emptyList()) else data.library)
                    app.likeStore.merge(data.likes)
                    vm.likes.refresh()
                    history.mergeRecents(data.recents)
                    vm.updatePlayerPrefs(data.player)
                    settings.choose(data.theme)
                    vm.showToast("备份已合并")
                }
            }) { Text("合并恢复") } },
            dismissButton = { TextButton({ pending = null }) { Text("取消") } })
    }
}
