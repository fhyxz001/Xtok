package com.tw.downloader.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.ui.screens.UpdateDialog
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    onDismiss: () -> Unit,
    onCheckUpdate: () -> Unit = {},
    onClearCache: () -> Unit = {},
    checkingUpdate: Boolean = false,
    updateError: String = "",
    updateDownloading: Boolean = false,
    updateProgress: Int = 0,
    showUpdateDialog: Boolean = false,
    latestVersion: String = "",
    latestApkUrl: String = "",
    onDismissUpdateDialog: () -> Unit = {},
    onDownloadUpdate: () -> Unit = {},
) {
    val context = LocalContext.current
    var cacheSize by remember { mutableStateOf(calcSheetCacheSize(context.cacheDir)) }
    var showClearDialog by remember { mutableStateOf(false) }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清除缓存", color = PureWhite) },
            text = { Text("确定清除所有缓存数据？", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    onClearCache()
                    cacheSize = "0 B"
                    showClearDialog = false
                }) { Text("清除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }

    if (showUpdateDialog) {
        UpdateDialog(
            checkingUpdate = checkingUpdate,
            updateError = updateError,
            updateDownloading = updateDownloading,
            updateProgress = updateProgress,
            latestVersion = latestVersion,
            latestApkUrl = latestApkUrl,
            onDismiss = onDismissUpdateDialog,
            onDownload = onDownloadUpdate,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        dragHandle = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(TextTertiary)
                )
                Spacer(Modifier.height(16.dp))
            }
        },
    ) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("设置", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = PureWhite)
            Spacer(Modifier.height(14.dp))

            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(BackgroundElevated)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !checkingUpdate) { onCheckUpdate() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("检查更新", fontSize = 14.5.sp, color = TextPrimary)
                    if (checkingUpdate) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Accent,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(
                            if (updateError.isNotEmpty()) "检查失败" else "",
                            fontSize = 12.5.sp,
                            color = Accent,
                        )
                    }
                }

                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Border))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showClearDialog = true }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("清除缓存", fontSize = 14.5.sp, color = TextPrimary)
                    Text(cacheSize, fontSize = 13.5.sp, color = TextSecondary)
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

private fun calcSheetCacheSize(dir: File): String {
    val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    return FormatUtils.fmtFileSize(bytes).ifEmpty { "0 B" }
}
