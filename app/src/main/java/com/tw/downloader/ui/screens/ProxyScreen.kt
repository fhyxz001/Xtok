package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.ProxyConfig
import com.tw.downloader.data.model.ProxyScheme
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.WaterfallViewModel

@Composable
fun ProxyScreen(
    vm: WaterfallViewModel,
    onBack: () -> Unit,
    onEditScheme: (ProxyScheme?) -> Unit,
) {
    val config = vm.proxyConfig
    var showDeleteDialog by remember { mutableStateOf<String?>(null) }

    fun save(newConfig: ProxyConfig) {
        vm.updateProxyConfig(newConfig)
    }

    if (showDeleteDialog != null) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = null },
            title = { Text("确认删除", color = TextPrimary) },
            text = { Text("确定要删除该代理方案吗？", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    val id = showDeleteDialog!!
                    val newSchemes = config.schemes.filter { it.id != id }
                    val newSelected = if (config.selectedId == id) {
                        newSchemes.firstOrNull()?.id ?: ""
                    } else config.selectedId
                    save(config.copy(schemes = newSchemes, selectedId = newSelected, enabled = config.enabled && newSchemes.isNotEmpty()))
                    showDeleteDialog = null
                }) { Text("删除", color = Error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = null }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }

    Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding()) {
        SubpageHeader("代理设置", onBack)
        LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
            item {
                SettingsGroup("连接") {
                    SettingSwitch(Icons.Rounded.Language, "全局 HTTP 代理",
                        checked = config.enabled && config.schemes.isNotEmpty(),
                        detail = if (config.schemes.isEmpty()) "请先添加代理方案" else "接口请求、封面、播放与下载均使用所选代理",
                        enabled = config.schemes.isNotEmpty()) { enabled ->
                        save(config.copy(enabled = enabled))
                        vm.clearProbeResult()
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Border)
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val result = vm.probeResult
                        val status = when {
                            result == null -> "检测视频源连接"
                            result.ok -> "连接正常 · HTTP ${result.statusCode ?: 200} · ${result.elapsedMs}ms"
                            else -> "连接失败 · ${result.error.orEmpty()}"
                        }
                        Text(status, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = when (result?.ok) { true -> Success; false -> Error; null -> TextSecondary })
                        ProbeButton(if (config.enabled && config.selectedId.isNotEmpty()) "检测连接" else "直连检测",
                            vm.probingProxy, vm.probingSchemeId == null) { vm.testProxyConnectivity() }
                    }
                }
            }
            item {
                ActionRow(AppIcons.Add, "添加代理方案", ActionInk, detail = "${config.schemes.size} 个方案") { onEditScheme(null) }
            }
            items(config.schemes, key = { it.id }) { scheme ->
                val selected = scheme.id == config.selectedId
                Column(Modifier.fillMaxWidth().background(Surface, posterShape)) {
                    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                        save(config.copy(selectedId = scheme.id))
                    }.heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(scheme.name, style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${scheme.host}:${scheme.port}", style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        RadioButton(selected, onClick = null)
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = Border)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                        ProbeButton("测试", vm.probingProxy, vm.probingSchemeId == scheme.id) {
                            vm.testProxyConnectivity(scheme, schemeTag = scheme.id)
                        }
                        TextButton(onClick = { onEditScheme(scheme) }) { Text("编辑", color = TextPrimary) }
                        TextButton(onClick = { showDeleteDialog = scheme.id }) { Text("删除", color = Error) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProbeButton(label: String, busy: Boolean, target: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = ActionInk)) {
        if (busy && target) CircularProgressIndicator(Modifier.size(18.dp), color = Success, strokeWidth = 2.dp)
        else Text(label)
    }
}
