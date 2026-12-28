package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.model.ProxyConfig
import com.tw.downloader.data.model.ProxyScheme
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
            title = { Text("确认删除", color = PureWhite) },
            text = { Text("确定要删除该代理方案吗？", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    val id = showDeleteDialog!!
                    val newSchemes = config.schemes.filter { it.id != id }
                    val newSelected = if (config.selectedId == id) {
                        newSchemes.firstOrNull()?.id ?: ""
                    } else config.selectedId
                    save(config.copy(schemes = newSchemes, selectedId = newSelected))
                    showDeleteDialog = null
                }) { Text("删除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = null }) { Text("取消", color = TextSecondary) }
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
                        painter = painterResource(R.drawable.ic_dy_back),
                        contentDescription = "返回",
                        tint = PureWhite,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("返回", fontSize = 14.sp, color = TextPrimary)
                }
                Text("代理设置", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
                Spacer(Modifier.width(56.dp))
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Global Proxy Toggle Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Surface)
                    .border(0.5.dp, Border, RoundedCornerShape(12.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("全局 HTTP 代理", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
                        Spacer(Modifier.height(2.dp))
                        Text("开启后接口请求、封面、视频播放与下载均走选中代理", fontSize = 11.5.sp, color = TextSecondary)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = config.enabled,
                        onCheckedChange = { enabled ->
                            save(config.copy(enabled = enabled))
                            vm.clearProbeResult()
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = PureWhite,
                            checkedTrackColor = Accent,
                            uncheckedThumbColor = TextSecondary,
                            uncheckedTrackColor = Fill,
                        ),
                    )
                }

                HorizontalDivider(color = Border, thickness = 0.5.dp)

                // Connectivity probe bar (matching reference /api/check-proxy)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        val res = vm.probeResult
                        when {
                            res == null -> Text("点击检测与 pektino.com 的连通性", fontSize = 12.sp, color = TextTertiary)
                            res.ok -> Text(
                                "连接正常 · HTTP ${res.statusCode ?: 200} · ${res.elapsedMs}ms",
                                fontSize = 12.sp,
                                color = Success,
                                fontWeight = FontWeight.Medium,
                            )
                            else -> Text(
                                "连接失败 · ${res.error.orEmpty()}",
                                fontSize = 12.sp,
                                color = Accent,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(com.tw.downloader.ui.components.DouyinGradients.brand)
                            .clickable(enabled = !vm.probingProxy) { vm.testProxyConnectivity() }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (vm.probingProxy && vm.probingSchemeId == null) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                strokeWidth = 1.8.dp,
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            Text(
                                if (config.enabled && config.selectedId.isNotEmpty()) "检测连接" else "直连检测",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = PureWhite,
                            )
                        }
                    }
                }
            }

            // Proxy Schemes List
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Surface)
                    .border(0.5.dp, Border, RoundedCornerShape(12.dp)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("代理方案", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Accent.copy(alpha = 0.16f))
                            .clickable { onEditScheme(null) }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text("+ 添加", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = Accent)
                    }
                }

                HorizontalDivider(color = Border, thickness = 0.5.dp)

                if (config.schemes.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("暂无代理方案", fontSize = 14.sp, color = TextSecondary)
                        Spacer(Modifier.height(4.dp))
                        Text("点击右上角「添加」创建 HTTP 代理", fontSize = 12.sp, color = TextTertiary)
                    }
                } else {
                    config.schemes.forEachIndexed { index, scheme ->
                        val isSelected = config.selectedId == scheme.id
                        val isTestingThis = vm.probingProxy && vm.probingSchemeId == scheme.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { save(config.copy(selectedId = scheme.id)) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .border(
                                        1.5.dp,
                                        if (isSelected) Accent else TextTertiary,
                                        CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSelected) {
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(Accent))
                                }
                            }

                            Spacer(Modifier.width(12.dp))

                            Column(Modifier.weight(1f)) {
                                Text(scheme.name, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = PureWhite)
                                Text("${scheme.host}:${scheme.port}", fontSize = 12.sp, color = TextSecondary)
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Fill)
                                        .clickable(enabled = !vm.probingProxy) {
                                            vm.testProxyConnectivity(scheme, schemeTag = scheme.id)
                                        }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                ) {
                                    if (isTestingThis) {
                                        CircularProgressIndicator(
                                            color = Success,
                                            strokeWidth = 1.6.dp,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    } else {
                                        Text("测试", fontSize = 11.5.sp, color = TextPrimary)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Fill)
                                        .clickable { onEditScheme(scheme) }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                ) {
                                    Text("编辑", fontSize = 11.5.sp, color = TextPrimary)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Accent.copy(alpha = 0.14f))
                                        .clickable { showDeleteDialog = scheme.id }
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                ) {
                                    Text("删除", fontSize = 11.5.sp, color = Accent)
                                }
                            }
                        }
                        if (index < config.schemes.size - 1) {
                            HorizontalDivider(
                                color = Border,
                                thickness = 0.5.dp,
                                modifier = Modifier.padding(horizontal = 14.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
