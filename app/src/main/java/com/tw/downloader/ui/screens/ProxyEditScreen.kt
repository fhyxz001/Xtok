package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.model.ProxyScheme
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
                Text(
                    if (scheme != null) "编辑方案" else "添加方案",
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = PureWhite,
                )
                Spacer(Modifier.width(56.dp))
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Surface)
                    .border(0.5.dp, Border, RoundedCornerShape(12.dp)),
            ) {
                FormRow(label = "方案名称", value = name, placeholder = "如：Clash 代理", onValueChange = { name = it; errorMsg = "" })
                HorizontalDivider(color = Border, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                FormRow(label = "服务器地址", value = host, placeholder = "如：127.0.0.1", onValueChange = { host = it; errorMsg = "" })
                HorizontalDivider(color = Border, thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                FormRow(
                    label = "端口",
                    value = port,
                    placeholder = "如：7890",
                    onValueChange = { port = it; errorMsg = "" },
                    keyboardType = KeyboardType.Number,
                )
            }

            if (errorMsg.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(errorMsg, fontSize = 12.5.sp, color = Accent, modifier = Modifier.padding(horizontal = 4.dp))
            }

            Spacer(Modifier.height(22.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .background(com.tw.downloader.ui.components.DouyinGradients.brand)
                    .clickable {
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
                    .padding(vertical = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("保存", fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = PureWhite)
            }
        }
    }
}

@Composable
private fun FormRow(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 14.5.sp,
            color = TextPrimary,
            modifier = Modifier.width(90.dp),
        )
        TextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = {
                Text(
                    placeholder,
                    fontSize = 13.5.sp,
                    color = TextTertiary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedTextColor = PureWhite,
                unfocusedTextColor = PureWhite,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = Accent,
            ),
            textStyle = LocalTextStyle.current.copy(fontSize = 14.5.sp, textAlign = TextAlign.End),
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
    }
}
