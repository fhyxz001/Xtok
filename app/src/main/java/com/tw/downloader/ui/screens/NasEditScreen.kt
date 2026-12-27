package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.ui.components.FilterChipPill
import com.tw.downloader.ui.theme.*

@Composable
fun NasEditScreen(
    existing: NasConnection?,
    onBack: () -> Unit,
    onSave: (NasConnection) -> Unit,
    onDelete: (String) -> Unit,
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var protocol by remember { mutableStateOf(existing?.protocol ?: NasProtocol.WEBDAV) }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf((existing?.port ?: 80).toString()) }
    var useTls by remember { mutableStateOf(existing?.useTls ?: false) }
    var basePath by remember { mutableStateOf(existing?.basePath ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var password by remember { mutableStateOf(existing?.password ?: "") }
    var showPassword by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    fun changeProtocol(next: NasProtocol) {
        if (next == protocol) return
        val currentPort = port.trim()
        if (next == NasProtocol.SMB && (currentPort.isEmpty() || currentPort == "80" || currentPort == "443")) {
            port = "445"
        } else if (next == NasProtocol.WEBDAV && (currentPort.isEmpty() || currentPort == "445")) {
            port = if (useTls) "443" else "80"
        }
        protocol = next
        errorMsg = ""
    }

    if (showDeleteConfirm && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除连接", color = PureWhite) },
            text = { Text("确定删除「${existing.name}」？", color = TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDelete(existing.id)
                }) { Text("删除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }

    Scaffold(
        containerColor = Background,
        contentWindowInsets = WindowInsets(0.dp),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onBack)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = PureWhite,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("返回", fontSize = 14.sp, color = TextPrimary)
                }
                Text(
                    if (existing != null) "编辑 NAS" else "添加 NAS",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = PureWhite,
                )
                Spacer(Modifier.width(56.dp))
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp)
                .padding(bottom = 28.dp),
        ) {
            NasField(
                label = "连接名称",
                value = name,
                onValueChange = { name = it; errorMsg = "" },
                placeholder = "如：家里的 NAS",
            )
            Spacer(Modifier.height(10.dp))

            Text("协议", fontSize = 12.5.sp, color = TextSecondary, modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NasProtocol.entries.forEach { option ->
                    FilterChipPill(
                        label = option.label,
                        active = protocol == option,
                        onClick = { changeProtocol(option) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            NasField(
                label = "主机地址",
                value = host,
                onValueChange = { host = it; errorMsg = "" },
                placeholder = "192.168.1.10",
                keyboardType = KeyboardType.Uri,
            )
            Spacer(Modifier.height(10.dp))

            NasField(
                label = "端口",
                value = port,
                onValueChange = { port = it; errorMsg = "" },
                placeholder = if (protocol == NasProtocol.SMB) "445" else if (useTls) "443" else "80",
                keyboardType = KeyboardType.Number,
            )
            Spacer(Modifier.height(10.dp))

            if (protocol == NasProtocol.WEBDAV) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Surface)
                        .clickable {
                            useTls = !useTls
                            val p = port.trim()
                            if (p == "80" || p == "443") port = if (useTls) "443" else "80"
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("使用 HTTPS", fontSize = 14.sp, color = TextPrimary)
                    Switch(
                        checked = useTls,
                        onCheckedChange = { checked ->
                            useTls = checked
                            val p = port.trim()
                            if (p == "80" || p == "443") port = if (checked) "443" else "80"
                        },
                        colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            NasField(
                label = if (protocol == NasProtocol.SMB) "共享名 / 子目录" else "根路径",
                value = basePath,
                onValueChange = { basePath = it; errorMsg = "" },
                placeholder = if (protocol == NasProtocol.SMB) "video 或 video/电影" else "/dav 或留空",
                supportingText = if (protocol == NasProtocol.SMB) {
                    "SMB 需包含共享名，如 video 或 video/电影"
                } else {
                    "如 /dav 或 /remote.php/dav/files/用户名，留空为服务器根目录"
                },
            )
            Spacer(Modifier.height(10.dp))

            NasField(
                label = "用户名",
                value = username,
                onValueChange = { username = it; errorMsg = "" },
                placeholder = if (protocol == NasProtocol.SMB) "可填 域\\用户" else "匿名可留空",
            )
            Spacer(Modifier.height(10.dp))

            NasField(
                label = "密码",
                value = password,
                onValueChange = { password = it; errorMsg = "" },
                placeholder = "密码",
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            )

            if (errorMsg.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(errorMsg, fontSize = 12.5.sp, color = Accent, modifier = Modifier.padding(horizontal = 4.dp))
            }

            Spacer(Modifier.height(20.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Accent)
                    .clickable {
                        val trimmedName = name.trim()
                        val trimmedHost = host.trim()
                        val portNum = port.trim().toIntOrNull()
                        val normalizedBase = basePath.trim().replace('\\', '/').trim('/')
                        when {
                            trimmedName.isEmpty() -> errorMsg = "请输入连接名称"
                            trimmedHost.isEmpty() -> errorMsg = "请输入主机地址"
                            portNum == null || portNum !in 1..65535 -> errorMsg = "端口必须为 1–65535 的整数"
                            protocol == NasProtocol.SMB && normalizedBase.isEmpty() ->
                                errorMsg = "SMB 需要填写共享名，如 video 或 video/电影"
                            else -> onSave(
                                NasConnection(
                                    id = existing?.id ?: "nas_${System.currentTimeMillis()}",
                                    name = trimmedName,
                                    protocol = protocol,
                                    host = trimmedHost,
                                    port = portNum,
                                    useTls = protocol == NasProtocol.WEBDAV && useTls,
                                    basePath = normalizedBase,
                                    username = username.trim(),
                                    password = password,
                                ),
                            )
                        }
                    }
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("保存", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
            }

            if (existing != null) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showDeleteConfirm = true }
                        .padding(vertical = 13.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("删除此连接", fontSize = 14.sp, color = Accent)
                }
            }
        }
    }
}

@Composable
private fun NasField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.5.sp) },
        placeholder = { Text(placeholder, fontSize = 13.sp, color = TextTertiary) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        supportingText = supportingText?.let { { Text(it, fontSize = 11.sp, color = TextTertiary) } },
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = PureWhite,
            unfocusedTextColor = PureWhite,
            focusedContainerColor = Surface,
            unfocusedContainerColor = Surface,
            focusedBorderColor = Accent,
            unfocusedBorderColor = Border,
            focusedLabelColor = Accent,
            unfocusedLabelColor = TextSecondary,
            cursorColor = Accent,
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = modifier.fillMaxWidth(),
    )
}
