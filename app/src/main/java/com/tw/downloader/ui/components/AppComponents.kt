package com.tw.downloader.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils

internal val barHeight = 54.dp
val pageGutter = 16.dp

enum class MainTab(val route: String, val label: String) {
    HOME("home", "首页"), DISCOVER("waterfall", "发现"),
    DOWNLOADS("downloads", "下载"), LOCAL("local", "本地"), MANAGER("manager", "我"),
}

@Composable
fun AppBottomBar(currentRoute: String, downloadProgress: Int?, failures: Int, onSelect: (MainTab) -> Unit) {
    val immersive = currentRoute == MainTab.HOME.route
    val ink = if (immersive) PureWhite else TextPrimary
    Row(Modifier.fillMaxWidth().background(if (immersive) Color.Black else BottomBarBg).navigationBarsPadding()
        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
        .height(barHeight).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        MainTab.entries.forEach { tab ->
            val selected = currentRoute == tab.route || (currentRoute == "nas" && tab == MainTab.LOCAL)
            val color by animateColorAsState(if (selected) ink else ink.copy(.68f), label = "navigation")
            Box(Modifier.weight(1f).fillMaxHeight().selectable(selected, role = Role.Tab) { onSelect(tab) }, Alignment.Center) {
                if (tab == MainTab.DOWNLOADS) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        BadgedBox(badge = {
                            if (failures > 0) Badge(containerColor = Heart, contentColor = PureWhite) {
                                Text(if (failures > 99) "99+" else failures.toString())
                            }
                        }) {
                            Box(Modifier.size(25.dp), contentAlignment = Alignment.Center) {
                                if (downloadProgress != null) CircularProgressIndicator(
                                    progress = { downloadProgress / 100f }, modifier = Modifier.fillMaxSize(),
                                    strokeWidth = 2.dp, color = if (immersive) Cyan else Accent, trackColor = color.copy(.22f))
                                Icon(Icons.Rounded.FileDownload, null, tint = color,
                                    modifier = Modifier.size(if (downloadProgress == null) 24.dp else 18.dp))
                            }
                        }
                        Text(if (downloadProgress == null) tab.label else "下载 $downloadProgress%", color = color,
                            fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                    }
                } else Text(tab.label, color = color, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 16.sp, maxLines = 1)
            }
        }
    }
}

/** Reserve the actual system insets and one app bar, not a hard-coded device-specific grid footer. */
@Composable
fun TabPage(content: @Composable ColumnScope.() -> Unit) {
    val bars = WindowInsets.navigationBars.add(WindowInsets(bottom = barHeight))
    Column(
        Modifier.fillMaxSize().background(Background)
            .windowInsetsPadding(WindowInsets.safeDrawing.union(bars)), content = content,
    )
}

@Composable
fun PageHeader(title: String, detail: String = "", actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = pageGutter, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextTertiary,
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, tint: Color = TextPrimary, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled) {
        Icon(icon, label, tint = if (enabled) tint else TextTertiary, modifier = Modifier.size(24.dp))
    }
}

@Composable
fun SearchHeader(query: String, hint: String, onChange: (String) -> Unit, onClose: () -> Unit, onSubmit: () -> Unit = {}) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = pageGutter, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(CircleShape).background(Surface).padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Search, null, tint = TextSecondary, modifier = Modifier.size(21.dp))
            BasicTextField(
                value = query, onValueChange = onChange, singleLine = true,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).focusRequester(focus),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                cursorBrush = SolidColor(Accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(); manager.clearFocus() }),
                decorationBox = { input ->
                    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(hint, color = TextTertiary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        input()
                    }
                },
            )
            if (query.isNotEmpty()) ToolButton(Icons.Rounded.Cancel, "清空", TextTertiary) { onChange(""); focus.requestFocus() }
        }
        TextButton(onClick = onClose) { Text("取消") }
    }
}

@Composable
fun FilterChipPill(label: String, active: Boolean, onClick: () -> Unit) {
    val tint by animateColorAsState(if (active) Accent else TextSecondary, label = "filter")
    Box(
        Modifier.heightIn(min = 44.dp).clip(CircleShape).selectable(active, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = tint, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.background(if (active) Accent.copy(.14f) else Surface, CircleShape)
                .padding(horizontal = 14.dp, vertical = 7.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SelectionBar(count: Int, all: Boolean, action: String, onCancel: () -> Unit, onAll: () -> Unit,
                 destructive: Boolean = false, enabled: Boolean = count > 0, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(BottomBarBg).navigationBarsPadding()
            .height(barHeight).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolButton(Icons.Rounded.Close, "退出多选", action = onCancel)
        Text("已选 $count", color = TextPrimary, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1)
        TextButton(onClick = onAll) { Text(if (all) "取消全选" else "全选") }
        Spacer(Modifier.width(6.dp))
        Button(onClick = onAction, enabled = enabled, colors = ButtonDefaults.buttonColors(
            containerColor = if (destructive) Error else Accent,
            contentColor = if (destructive) MaterialTheme.colorScheme.onError else OnAccent,
        )) { Text(action) }
    }
}

@Composable
fun EmptyPanel(icon: ImageVector, title: String, detail: String, actionLabel: String = "", onAction: () -> Unit = {},
               extra: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(76.dp).background(Accent.copy(.09f), CircleShape), Alignment.Center) {
            Icon(icon, null, tint = Accent, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        if (actionLabel.isNotEmpty()) Button(onClick = onAction) { Text(actionLabel) }
        extra()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = BackgroundElevated,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(title, color = TextPrimary, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            content()
        }
    }
}

@Composable
internal fun SettingSwitch(icon: ImageVector, label: String, checked: Boolean, detail: String = "", change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TextPrimary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun SettingsGroup(title: String, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Surface, posterShape).padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = Accent,
            modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 4.dp))
        body()
    }
}

@Composable
fun ActionRow(icon: ImageVector, label: String, color: Color = TextPrimary, detail: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 54.dp)
        .padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = color, modifier = Modifier.weight(1f))
        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 155.dp))
    }
}

fun openExternalUrl(context: Context, rawUrl: String?) {
    val safe = FormatUtils.safeHttpUrl(rawUrl) ?: return
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safe)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun SubpageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolButton(Icons.Rounded.ChevronLeft, "返回", action = onBack)
        Text(title, style = MaterialTheme.typography.titleLarge, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
