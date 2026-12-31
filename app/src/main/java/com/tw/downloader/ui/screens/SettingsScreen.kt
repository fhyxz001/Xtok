package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.PreviewPolicy
import com.tw.downloader.TwApp
import com.tw.downloader.data.model.ResumePolicy
import com.tw.downloader.data.update.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel

private enum class SettingsPanel { RESUME, GESTURES, THEME, HISTORY, NETWORK, PREVIEW, STORAGE, ABOUT, UPDATE_ROUTE }

@Composable
fun SettingsScreen(vm: WaterfallViewModel, onBack: () -> Unit, onProxy: () -> Unit, onPreferences: () -> Unit) {
    val personal = (LocalContext.current.applicationContext as TwApp).personal
    val history = vm.playbackHistory
    var panel by rememberSaveable { mutableStateOf<SettingsPanel?>(null) }
    var disableHistory by rememberSaveable { mutableStateOf(false) }
    var routeFromError by rememberSaveable { mutableStateOf(false) }
    fun close() { panel = null }

    Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding()) {
        SubpageHeader("设置", onBack)
        LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
            item {
                SettingsGroup("播放") {
                    SettingSwitch(AppIcons.Muted, "静音播放", vm.playerPrefs.muted) { muted ->
                        vm.updatePlayerPrefs(vm.playerPrefs.copy(muted = muted))
                    }
                    ActionRow(Icons.Rounded.PlayCircleOutline, "再次打开视频时", detail = vm.playerPrefs.resumePolicy.label) { panel = SettingsPanel.RESUME }
                    ActionRow(AppIcons.Filter, "播放手势") { panel = SettingsPanel.GESTURES }
                }
            }
            item {
                SettingsGroup("浏览") {
                    ActionRow(Icons.Rounded.Palette, "主题", detail = personal.theme.label) { panel = SettingsPanel.THEME }
                    ActionRow(AppIcons.Filter, "内容偏好", onClick = onPreferences)
                }
            }
            item {
                SettingsGroup("隐私与网络") {
                    ActionRow(AppIcons.History, "播放历史", detail = if (history.persistent) "保存在此设备" else "仅本次使用") { panel = SettingsPanel.HISTORY }
                    ActionRow(Icons.Rounded.Wifi, "网络与流量") { panel = SettingsPanel.NETWORK }
                }
            }
            item {
                SettingsGroup("应用维护") {
                    ActionRow(Icons.Rounded.Storage, "存储与备份") { panel = SettingsPanel.STORAGE }
                    ActionRow(Icons.Rounded.Info, "关于与更新", detail = vm.currentVersionName) { panel = SettingsPanel.ABOUT }
                }
            }
        }
    }

    when (panel) {
        SettingsPanel.RESUME -> ActionSheet("再次打开视频时", ::close) {
            ResumePolicy.entries.forEach { policy ->
                ChoiceRow(policy.label, vm.playerPrefs.resumePolicy == policy) {
                    vm.updatePlayerPrefs(vm.playerPrefs.copy(resumePolicy = policy)); close()
                }
            }
        }
        SettingsPanel.GESTURES -> ActionSheet("播放手势", ::close) {
            SettingsNote("上下滑切换视频；横滑快进/快退；左侧竖滑调亮度、右侧竖滑调音量；双指缩放；长按中间打开菜单，长按两侧倍速播放；双击点赞。")
            val prefs = vm.playerPrefs
            SettingSwitch(AppIcons.Filter, "横滑快进/快退", prefs.seekGesture) {
                vm.updatePlayerPrefs(prefs.copy(seekGesture = it))
            }
            SettingSwitch(Icons.Rounded.BrightnessMedium, "左侧竖滑调亮度", prefs.brightnessGesture) {
                vm.updatePlayerPrefs(prefs.copy(brightnessGesture = it))
            }
            SettingSwitch(AppIcons.Sound, "右侧竖滑调音量", prefs.volumeGesture) {
                vm.updatePlayerPrefs(prefs.copy(volumeGesture = it))
            }
            SettingSwitch(Icons.Rounded.ZoomIn, "双指缩放", prefs.zoomGesture) {
                vm.updatePlayerPrefs(prefs.copy(zoomGesture = it))
            }
        }
        SettingsPanel.THEME -> ActionSheet("主题", ::close) {
            AppTheme.choices.forEach { theme ->
                ChoiceRow(theme.label, personal.theme == theme) { personal.choose(theme); close() }
            }
        }
        SettingsPanel.HISTORY -> ActionSheet("播放历史", ::close) {
            SettingSwitch(AppIcons.History, "保留播放历史", history.persistent,
                if (history.persistent) "保存在此设备，下次可继续观看" else "仅本次使用，重启后不保留") { keep ->
                if (keep) vm.playbackStore.setPersistence(true) else { close(); disableHistory = true }
            }
            if (vm.playbackStore.storageError) Text("播放记录读写失败，请检查设备存储空间。", color = Error, modifier = Modifier.padding(16.dp))
        }
        SettingsPanel.NETWORK -> ActionSheet("网络与流量", ::close) {
            ActionRow(Icons.Rounded.MotionPhotosOn, "动态封面预览", detail = personal.previews.label) { panel = SettingsPanel.PREVIEW }
            SettingSwitch(Icons.Rounded.Wifi, "仅 Wi-Fi 时预加载视频", vm.playerPrefs.wifiOnly,
                "限制后台提前加载，不影响手动播放和下载") { only ->
                vm.updatePlayerPrefs(vm.playerPrefs.copy(wifiOnly = only))
            }
            val proxy = vm.proxyConfig.takeIf { it.enabled }?.let { cfg -> cfg.schemes.find { it.id == cfg.selectedId } }
            ActionRow(Icons.Rounded.Language, "代理设置", detail = proxy?.name ?: "直连") { close(); onProxy() }
            SettingsNote("如需限制文件下载，请在「下载中心 → 下载设置」中开启「仅 Wi-Fi 下载」。")
        }
        SettingsPanel.PREVIEW -> ActionSheet("动态封面预览", { panel = SettingsPanel.NETWORK }) {
            SettingsNote("点击封面的预览按钮才会播放预览，不影响正常播放或下载。")
            PreviewPolicy.entries.forEach { policy ->
                ChoiceRow(policy.label, personal.previews == policy) { personal.preview(policy); panel = SettingsPanel.NETWORK }
            }
        }
        SettingsPanel.ABOUT -> ActionSheet("关于与更新", ::close) {
            SettingsNote("当前版本：${vm.currentVersionName} (build ${vm.currentVersionCode})")
            ActionRow(Icons.Rounded.SystemUpdate, "检查更新", detail = if (vm.checkingUpdate) "检查中…" else "") {
                if (!vm.checkingUpdate) { close(); vm.checkUpdate() }
            }
            ActionRow(Icons.Rounded.Public, "更换更新线路", detail = vm.mirrorSelection.displayLabel()) {
                routeFromError = false; panel = SettingsPanel.UPDATE_ROUTE
            }
        }
        SettingsPanel.UPDATE_ROUTE -> UpdateRouteSheet(vm) { panel = if (routeFromError) null else SettingsPanel.ABOUT }
        SettingsPanel.STORAGE, null -> Unit
    }

    StorageOptions(vm, open = panel == SettingsPanel.STORAGE, onClose = ::close)
    if (disableHistory) AlertDialog(onDismissRequest = { disableHistory = false },
        title = { Text("改为仅本次使用？") },
        text = { Text("这会清除设备上保存的播放历史、续播进度和已看记录。本次使用仍可查看，重启后不再保留。喜欢和已下载文件不受影响。") },
        confirmButton = { TextButton({ vm.playbackStore.setPersistence(false); disableHistory = false }) { Text("确认清除", color = Error) } },
        dismissButton = { TextButton({ disableHistory = false }) { Text("取消") } },
    )
    if (vm.showUpdateDialog && panel == null && !disableHistory) UpdateDialog(
        checkingUpdate = vm.checkingUpdate,
        updateError = vm.updateError,
        updateDownloading = vm.updateDownloading,
        updateProgress = vm.updateProgress,
        mirrorLabel = vm.updateMirrorLabel,
        release = vm.pendingRelease,
        needsInstallPermission = vm.needsInstallPermission,
        currentVersionLabel = vm.currentVersionName,
        hasReadyApk = vm.pendingInstallApk?.exists() == true,
        onDismiss = vm::dismissUpdateDialog,
        onCancelDownload = vm::cancelUpdateDownload,
        onCheckUpdate = vm::checkUpdate,
        onDownload = vm::downloadUpdate,
        onInstall = vm::installPendingApk,
        onChangeRoute = { routeFromError = true; panel = SettingsPanel.UPDATE_ROUTE },
    )
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, select: () -> Unit) {
    ActionRow(if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
        label, color = if (selected) ActionInk else TextPrimary, onClick = select)
}

@Composable
private fun SettingsNote(note: String) {
    Text(note, Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = TextSecondary)
}

@Composable
private fun UpdateRouteSheet(vm: WaterfallViewModel, close: () -> Unit) {
    var customMirrorDialog by rememberSaveable { mutableStateOf(false) }
    var customMirrorInput by rememberSaveable { mutableStateOf(vm.mirrorSelection.customUrl) }
    var customMirrorError by rememberSaveable { mutableStateOf("") }
    if (!customMirrorDialog) {
        ActionSheet("更换更新线路", close) {
            SettingsNote("默认自动选择线路；当前线路不可用时，会尝试其他线路。")
            val activeMode = vm.mirrorSelection.mode
            val entries = buildList {
                add(MIRROR_AUTO to "自动（推荐）")
                BUILTIN_MIRRORS.forEach { add(it to it) }
                add(MIRROR_DIRECT to "GitHub 直连（不加前缀）")
                add(MIRROR_CUSTOM to (vm.mirrorSelection.customUrl.takeIf { it.isNotBlank() }?.let { "自定义（$it）" } ?: "自定义"))
            }
            entries.forEach { (mode, label) ->
                val selected = activeMode == mode
                ActionRow(
                    if (selected) Icons.Rounded.Check else Icons.Rounded.Public,
                    label,
                    if (selected) ActionInk else TextPrimary,
                ) {
                    if (mode == MIRROR_CUSTOM) {
                        customMirrorInput = vm.mirrorSelection.customUrl
                        customMirrorError = ""
                        customMirrorDialog = true
                    } else {
                        vm.selectUpdateMirror(mode)
                        close()
                    }
                }
            }
        }
    }
    if (customMirrorDialog) {
        AlertDialog(
            onDismissRequest = { customMirrorDialog = false },
            containerColor = BackgroundElevated,
            title = { Text("自定义更新线路", color = TextPrimary) },
            text = {
                Column {
                    OutlinedTextField(
                        value = customMirrorInput,
                        onValueChange = {
                            customMirrorInput = it
                            customMirrorError = ""
                        },
                        singleLine = true,
                        placeholder = { Text("https://mirror.example.com", color = TextTertiary) },
                        isError = customMirrorError.isNotEmpty(),
                        supportingText = if (customMirrorError.isNotEmpty()) {
                            { Text(customMirrorError, color = Error) }
                        } else {
                            { Text("必须以 https:// 开头，保存时自动去除末尾斜杠", color = TextTertiary) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val normalized = AppUpdater.normalizeCustomMirror(customMirrorInput)
                    if (normalized == null) {
                        customMirrorError = "请输入有效的 https:// 镜像地址（不能含账号或参数）"
                    } else {
                        vm.selectUpdateMirror(MIRROR_CUSTOM, normalized)
                        customMirrorDialog = false
                        vm.showToast("已保存更新线路")
                        close()
                    }
                }) { Text("保存", color = ActionInk) }
            },
            dismissButton = {
                TextButton(onClick = { customMirrorDialog = false }) {
                    Text("取消", color = TextSecondary)
                }
            },
        )
    }
}

@Composable
internal fun UpdateDialog(
    checkingUpdate: Boolean,
    updateError: String,
    updateDownloading: Boolean,
    updateProgress: Int,
    mirrorLabel: String,
    release: ReleaseInfo?,
    currentVersionLabel: String,
    needsInstallPermission: Boolean,
    hasReadyApk: Boolean,
    onDismiss: () -> Unit,
    onCancelDownload: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onChangeRoute: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!updateDownloading) onDismiss() },
        title = {
            Text(
                when {
                    checkingUpdate -> "检查更新"
                    updateDownloading -> "正在下载更新"
                    hasReadyApk && needsInstallPermission -> "需要安装权限"
                    updateError.isNotEmpty() -> "更新失败"
                    release != null -> "发现新版本"
                    else -> "已是最新版本"
                },
                color = TextPrimary,
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when {
                    checkingUpdate -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Accent,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text("正在通过镜像检查更新...", fontSize = 13.5.sp, color = TextSecondary)
                        }
                    }
                    updateDownloading -> {
                        Column {
                            Text(
                                "来源：${mirrorLabel.ifBlank { "自动" }}",
                                fontSize = 12.5.sp,
                                color = TextTertiary,
                            )
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(
                                progress = { updateProgress / 100f },
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = Accent,
                                trackColor = Fill,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (updateProgress >= 100) "正在校验安装包..." else "$updateProgress%",
                                fontSize = 12.sp,
                                color = TextSecondary,
                            )
                        }
                    }
                    updateError.isNotEmpty() -> {
                        Text(updateError, fontSize = 13.sp, color = Error)
                        if (!hasReadyApk && !needsInstallPermission) {
                            TextButton(onClick = onChangeRoute) { Text("更换更新线路") }
                        }
                    }
                    hasReadyApk && needsInstallPermission -> {
                        Text(
                            "安装包已通过大小、SHA-256 与签名校验。请在系统设置中开启「安装未知应用」后返回点击安装。",
                            fontSize = 13.5.sp,
                            color = TextSecondary,
                        )
                    }
                    release == null -> {
                        Text(
                            "当前已是最新版本：$currentVersionLabel",
                            fontSize = 13.5.sp,
                            color = TextSecondary,
                        )
                    }
                    else -> {
                        val versionText = buildString {
                            append(release.versionName)
                            release.buildNumber?.let { append(" (build $it)") }
                        }
                        Text("新版本：$versionText", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        if (release.apk.sizeBytes > 0L) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "大小：${FormatUtils.fmtFileSize(release.apk.sizeBytes)}",
                                fontSize = 12.5.sp,
                                color = TextSecondary,
                            )
                        }
                        if (mirrorLabel.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text("查询源：$mirrorLabel", fontSize = 12.sp, color = TextTertiary)
                        }
                        Spacer(Modifier.height(10.dp))
                        Text("更新内容", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = TextSecondary)
                        Spacer(Modifier.height(4.dp))
                        Text(release.notes, fontSize = 13.sp, color = TextPrimary)
                    }
                }
            }
        },
        confirmButton = {
            when {
                checkingUpdate || updateDownloading -> Unit
                hasReadyApk && needsInstallPermission -> TextButton(onClick = onInstall) {
                    Text("去授权 / 安装", color = ActionInk)
                }
                updateError.isNotEmpty() && release == null -> TextButton(onClick = onCheckUpdate) {
                    Text("重新检查", color = ActionInk)
                }
                release != null -> TextButton(onClick = onDownload) {
                    Text(if (updateError.isEmpty()) "立即更新" else "重试", color = ActionInk)
                }
            }
        },
        dismissButton = {
            when {
                updateDownloading -> TextButton(onClick = onCancelDownload) {
                    Text("取消", color = TextSecondary)
                }
                release != null && updateError.isEmpty() -> TextButton(onClick = onDismiss) {
                    Text("稍后", color = TextSecondary)
                }
                else -> TextButton(onClick = onDismiss) {
                    Text("关闭", color = TextSecondary)
                }
            }
        },
        containerColor = Surface,
    )
}
