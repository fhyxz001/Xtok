package com.tw.downloader.ui.screens

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.ProxyScheme
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*

@Composable
fun ProxyEditScreen(
    scheme: ProxyScheme?,
    onBack: () -> Unit,
    onSave: (ProxyScheme) -> Unit,
) {
    var name by remember { mutableStateOf(scheme?.name ?: "") }
    var host by remember { mutableStateOf(scheme?.host ?: "") }
    var port by remember { mutableStateOf(scheme?.port?.toString() ?: "") }
    var errorMsg by remember { mutableStateOf("") }

    Scaffold(
        containerColor = Background,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        topBar = {
            Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
                SubpageHeader(if (scheme != null) "编辑方案" else "添加方案", onBack)
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding).imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = pageGutter).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ConnectionField("方案名称", name, { name = it; errorMsg = "" }, "如：Clash 代理")
            ConnectionField("服务器地址", host, { host = it; errorMsg = "" }, "如：127.0.0.1", KeyboardType.Uri)
            ConnectionField("端口", port, { port = it; errorMsg = "" }, "如：7890", KeyboardType.Number)
            if (errorMsg.isNotEmpty()) {
                Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = Error, modifier = Modifier.padding(horizontal = 4.dp))
            }
            Spacer(Modifier.height(2.dp))
            SaveConnectionButton {
                val trimName = name.trim()
                val trimHost = host.trim()
                val trimPort = port.trim().toIntOrNull()

                when {
                    trimName.isEmpty() -> errorMsg = "请输入方案名称"
                    trimHost.isEmpty() -> errorMsg = "请输入服务器地址"
                    trimPort == null || trimPort !in 1..65535 -> errorMsg = "端口必须为 1–65535 的整数"
                    else -> onSave(
                        ProxyScheme(
                            id = scheme?.id ?: "proxy_${System.currentTimeMillis()}",
                            name = trimName,
                            host = trimHost,
                            port = trimPort,
                        )
                    )
                }
            }
        }
    }
}
