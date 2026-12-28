package com.tw.downloader.ui.screens

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.tw.downloader.MainActivity
import com.tw.downloader.PreviewPolicy
import com.tw.downloader.TwApp
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class Option { THEME, PREVIEW, BACKUP, RESET }

@Composable
internal fun PersonalOptions(vm: WaterfallViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext as TwApp
    val settings = app.personal
    val interests = vm.recommendations
    var option by remember { mutableStateOf<Option?>(null) }
    fun close() { option = null }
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
    Column(Modifier.background(Surface, posterShape)) {
        ActionRow(Icons.Rounded.Palette, "主题", detail = settings.theme.label) { option = Option.THEME }
        ActionRow(Icons.Rounded.MotionPhotosOn, "动态封面预览", detail = settings.previews.label) { option = Option.PREVIEW }
        ActionRow(Icons.Rounded.AutoAwesome, "在本机学习推荐偏好", detail = when {
            !interests.enabled -> "关闭"
            vm.playbackHistory.incognito -> "无痕暂停"
            else -> "开启"
        }) { interests.enable(!interests.enabled) }
        Text("仅用于「推荐」频道，参考喜欢、收藏、下载、看完和快速划过的作者，不上传偏好。",
            Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
        ActionRow(Icons.Rounded.RestartAlt, "清除推荐偏好") { option = Option.RESET }
        ActionRow(Icons.Rounded.Lock, "应用锁", detail = if (settings.locked) "离开 30 秒后锁定" else "关闭") {
            (context as? MainActivity)?.changeLock()
        }
        val forceSecure = settings.locked && Build.VERSION.SDK_INT < 33
        ActionRow(Icons.Rounded.Screenshot, "禁止截图和投屏", detail = when {
            forceSecure -> "随应用锁开启"
            settings.secure -> "开启"
            else -> "关闭"
        }) { if (!forceSecure) settings.preventCapture(!settings.secure) }
        ActionRow(Icons.Rounded.Backup, "数据备份与恢复", detail = if (busy) "处理中…" else "JSON") {
            if (!busy) option = Option.BACKUP
        }
    }
    when (option) {
        Option.THEME -> ActionSheet("主题", ::close) {
            AppTheme.entries.forEach { theme ->
                ActionRow(if (settings.theme == theme) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    theme.label) { settings.choose(theme); close() }
            }
        }
        Option.PREVIEW -> ActionSheet("动态封面 · 点击预览按钮，长按横拖定位", ::close) {
            PreviewPolicy.entries.forEach { policy ->
                ActionRow(if (settings.previews == policy) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    policy.label) { settings.preview(policy); close() }
            }
        }
        Option.RESET -> AlertDialog(onDismissRequest = ::close, title = { Text("清除推荐偏好？") },
            text = { Text("删除本机学习的作者权重和完播偏好，保留喜欢、收藏、关注和观看历史。") },
            confirmButton = { TextButton({ interests.clear(); close() }) { Text("清除", color = Error) } },
            dismissButton = { TextButton(::close) { Text("取消") } })
        Option.BACKUP -> ActionSheet("数据备份与恢复", ::close) {
            Text("明文文件包含喜欢、合集、书签、搜索记录、最近播放进度、主题和播放器设置，可能含视频链接及文件名。无痕时不导出搜索和播放记录。请妥善保管，仅导入可信备份。",
                Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Text("不包含视频文件、NAS 连接、密码、代理、应用锁或推荐偏好。仅恢复能匹配本机已有连接的 NAS 条目。",
                Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
            ActionRow(Icons.Rounded.UploadFile, "导出备份") { close(); export.launch("TwDownloader-backup.json") }
            ActionRow(Icons.Rounded.Restore, "选择备份恢复") { close(); restore.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        }
        null -> Unit
    }
    pending?.let { data ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("确认合并备份？") },
            text = { Text("${data.library.albums.size} 个合集、${data.likes.size} 个喜欢、${data.library.marks.values.sumOf { it.size }} 个书签。保留本机已有记录，恢复备份中的主题和播放器设置。") },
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
