package com.tw.downloader.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.isLanHost
import com.tw.downloader.data.nas.movedTo
import com.tw.downloader.data.nas.withEditedPassword
import androidx.activity.compose.BackHandler
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*

@Composable
fun NasEditScreen(
    existing: NasConnection?,
    saving: Boolean,
    saveError: String,
    onBack: () -> Unit,
    onSave: (NasConnection) -> Unit,
    onDelete: (String) -> Unit,
) {
    BackHandler { if (!saving) onBack() }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var protocol by remember { mutableStateOf(existing?.protocol ?: NasProtocol.WEBDAV) }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf((existing?.port ?: 5005).toString()) }
    var useTls by remember { mutableStateOf(existing?.useTls ?: false) }
    var basePath by remember { mutableStateOf(existing?.basePath ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf("") }
    var rememberPassword by remember { mutableStateOf(existing?.rememberPassword ?: true) }
    var clearPassword by remember { mutableStateOf(false) }
    var sameDevice by remember { mutableStateOf(false) }
    val moved = existing != null && host.trim().isNotEmpty() && !host.trim().equals(existing.host, ignoreCase = true)
    val keepPassword = !clearPassword && !existing?.password.isNullOrEmpty()
    var showPassword by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    fun changeProtocol(next: NasProtocol) {
        if (next == protocol) return
        val currentPort = port.trim()
        when (next) {
            NasProtocol.SMB -> if (currentPort.isEmpty() || currentPort in listOf("80", "443", "5005", "5244")) port = "445"
            NasProtocol.OPENLIST -> if (currentPort.isEmpty() || currentPort in listOf("80", "443", "445", "5005")) port = if (useTls) "443" else "5244"
            NasProtocol.WEBDAV -> if (currentPort.isEmpty() || currentPort in listOf("80", "445", "5244")) port = if (useTls) "443" else "5005"
        }
        protocol = next
        errorMsg = ""
    }

    if (showDeleteConfirm && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除连接", color = TextPrimary) },
            text = { Text("确定删除「${existing.name}」？", color = TextSecondary, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDelete(existing.id)
                }) { Text("删除", color = Error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }

    Scaffold(
        containerColor = Background,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        topBar = {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                SubpageHeader(if (existing != null) "编辑连接" else "添加连接") { if (!saving) onBack() }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding).imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = pageGutter)
                .padding(bottom = 28.dp),
        ) {
            ConnectionField(
                label = "连接名称",
                value = name,
                onValueChange = { name = it; errorMsg = "" },
                placeholder = "如：家里的 NAS",
            )
            Spacer(Modifier.height(10.dp))

            Text("协议", style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NasProtocol.entries.forEach { option ->
                    FilterChipPill(option.label, protocol == option) { changeProtocol(option) }
                }
            }
            Spacer(Modifier.height(10.dp))

            ConnectionField(
                label = "主机地址",
                value = host,
                onValueChange = { host = it; errorMsg = "" },
                placeholder = "192.168.1.10",
                keyboardType = KeyboardType.Uri,
            )
            if (moved) {
                ConnectionSwitch("仍是同一台 NAS，只是换了地址", sameDevice, enabled = !saving) { sameDevice = it; errorMsg = "" }
                Text(if (sameDevice) "保留播放历史、离线缓存和索引，已保存的密码会发送到新地址。" else "按新的 NAS 处理，需要重新输入密码。",
                    color = TextSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 4.dp))
            }
            if (protocol != NasProtocol.SMB && !useTls && host.isNotBlank() && !isLanHost(host)) {
                Text("这不是局域网 IP。使用 HTTP 时账号和密码会明文传输，建议打开 HTTPS。",
                    color = Error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            }
            Spacer(Modifier.height(10.dp))

            ConnectionField(
                label = "端口",
                value = port,
                onValueChange = { port = it; errorMsg = "" },
                placeholder = when (protocol) {
                    NasProtocol.SMB -> "445"
                    NasProtocol.OPENLIST -> if (useTls) "443" else "5244"
                    NasProtocol.WEBDAV -> if (useTls) "443" else "5005"
                },
                keyboardType = KeyboardType.Number,
            )
            Spacer(Modifier.height(10.dp))

            if (protocol == NasProtocol.WEBDAV || protocol == NasProtocol.OPENLIST) {
                ConnectionSwitch("使用 HTTPS", useTls, enabled = !saving) { checked ->
                    useTls = checked
                    if (port.trim() in listOf("80", "443", "5005", "5244")) {
                        port = if (checked) "443" else if (protocol == NasProtocol.OPENLIST) "5244" else "5005"
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            ConnectionField(
                label = if (protocol == NasProtocol.SMB) "共享名 / 子目录" else "根路径",
                value = basePath,
                onValueChange = { basePath = it; errorMsg = "" },
                placeholder = when (protocol) {
                    NasProtocol.SMB -> "video 或 video/电影"
                    NasProtocol.OPENLIST -> "/115 或留空"
                    NasProtocol.WEBDAV -> "/dav 或留空"
                },
                supportingText = when (protocol) {
                    NasProtocol.SMB -> "SMB 需包含共享名，如 video 或 video/电影"
                    NasProtocol.OPENLIST -> "OpenList/AList 挂载路径（如 /115），留空为根目录"
                    NasProtocol.WEBDAV -> "如 /dav 或 /remote.php/dav/files/用户名，留空为服务器根目录"
                },
            )
            Spacer(Modifier.height(10.dp))

            ConnectionField(
                label = if (protocol == NasProtocol.OPENLIST) "用户名（Token 登录留空）" else "用户名",
                value = username,
                onValueChange = { username = it; errorMsg = "" },
                placeholder = when (protocol) {
                    NasProtocol.SMB -> "可填 域\\用户"
                    NasProtocol.OPENLIST -> "使用 Token 登录时留空"
                    NasProtocol.WEBDAV -> "匿名可留空"
                },
            )
            Spacer(Modifier.height(10.dp))

            ConnectionField(
                label = "密码",
                value = password,
                onValueChange = { password = it; errorMsg = "" },
                placeholder = if (keepPassword) "留空保留原密码" else "密码",
                keyboardType = KeyboardType.Password,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            )

            ConnectionSwitch("在本机加密保存密码", rememberPassword, enabled = !saving) { rememberPassword = it }
            if (!rememberPassword) Text("密码只在本次使用中有效，重启后需重新输入。", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            if (existing?.passwordRequired == true && password.isEmpty()) {
                TextButton(onClick = { clearPassword = !clearPassword; errorMsg = "" }) {
                    Text(if (clearPassword) "将清除原密码 · 撤销" else "清除原密码")
                }
            }
            if (saveError.isNotBlank()) Text(saveError, color = Error, style = MaterialTheme.typography.bodySmall)
            if (errorMsg.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = Error, modifier = Modifier.padding(horizontal = 4.dp))
            }

            Spacer(Modifier.height(20.dp))

            SaveConnectionButton(saving) {
                val trimmedName = name.trim()
                val trimmedHost = host.trim()
                val portNum = port.trim().toIntOrNull()
                val normalizedBase = basePath.trim().replace('\\', '/').trim('/')
                when {
                    trimmedName.isEmpty() -> errorMsg = "请输入连接名称"
                    trimmedHost.isEmpty() -> errorMsg = "请输入主机地址"
                    trimmedHost.any { it in "@/?#\\" || it.isWhitespace() } -> errorMsg = "只填写主机名或 IP，不要包含账号、密码或路径"
                    trimmedHost.count { it == ':' } == 1 -> errorMsg = "端口请填在下面的「端口」一栏"
                    portNum == null || portNum !in 1..65535 -> errorMsg = "端口必须为 1–65535 的整数"
                    protocol == NasProtocol.SMB && normalizedBase.isEmpty() ->
                        errorMsg = "SMB 需要填写共享名，如 video 或 video/电影"
                    else -> {
                        val edited = NasConnection(
                            id = existing?.id ?: "nas_${System.currentTimeMillis()}",
                            name = trimmedName,
                            protocol = protocol,
                            host = trimmedHost,
                            port = portNum,
                            useTls = (protocol == NasProtocol.WEBDAV || protocol == NasProtocol.OPENLIST) && useTls,
                            basePath = normalizedBase,
                            username = username.trim(),
                            password = password,
                            rememberPassword = rememberPassword,
                            identityHost = when {
                                existing == null || (moved && !sameDevice) -> ""
                                moved -> existing?.movedTo(trimmedHost)?.identityHost.orEmpty()
                                else -> existing?.identityHost.orEmpty()
                            },
                        ).withEditedPassword(existing, clearPassword, moved && sameDevice)
                        if (edited == null) errorMsg = "请重新输入密码或明确清除原密码"
                        else onSave(edited)
                    }
                }
            }
            if (existing != null) {
                Spacer(Modifier.height(10.dp))
                TextButton(onClick = { showDeleteConfirm = true }, enabled = !saving,
                    colors = ButtonDefaults.textButtonColors(contentColor = Error),
                    modifier = Modifier.fillMaxWidth()) { Text("删除此连接") }
            }
        }
    }
}
