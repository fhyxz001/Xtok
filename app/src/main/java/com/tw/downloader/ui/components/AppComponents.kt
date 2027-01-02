package com.tw.downloader.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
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
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils

val pageGutter = 16.dp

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
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineLarge, color = TextPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextTertiary,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        actions()
    }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, tint: Color = TextPrimary, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled) {
        Icon(icon, label, tint = if (enabled) tint else TextPrimary.copy(.32f), modifier = Modifier.size(24.dp))
    }
}

@Composable
fun SearchHeader(query: String, hint: String, onChange: (String) -> Unit, onClose: () -> Unit, onSubmit: () -> Unit = {}) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    fun submit() { onSubmit(); manager.clearFocus() }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolButton(AppIcons.Back, "返回", action = onClose)
        Row(
            Modifier.weight(1f).clip(MaterialTheme.shapes.small).background(SurfaceVariant).padding(start = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Search, null, tint = TextSecondary, modifier = Modifier.size(18.dp))
            BasicTextField(
                value = query, onValueChange = onChange, singleLine = true,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).focusRequester(focus),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                cursorBrush = SolidColor(Accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                decorationBox = { input ->
                    Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(hint, color = TextTertiary, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        input()
                    }
                },
            )
            if (query.isNotEmpty()) IconButton(onClick = { onChange(""); focus.requestFocus() }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.Cancel, "清空", tint = TextTertiary, modifier = Modifier.size(18.dp))
            }
        }
        TextButton(onClick = ::submit) { Text("搜索", color = ActionInk, style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
fun FilterChipPill(label: String, active: Boolean, onClick: () -> Unit) {
    val tint by animateColorAsState(if (active) Background else TextSecondary, label = "filter text")
    val fill by animateColorAsState(if (active) TextPrimary else Surface, label = "filter fill")
    val shape = MaterialTheme.shapes.small
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape).selectable(active, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = tint, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.background(fill, shape)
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
        ToolButton(AppIcons.Close, "退出多选", action = onCancel)
        Text("已选 $count", color = TextPrimary, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1)
        TextButton(onClick = onAll) { Text(if (all) "取消全选" else "全选", color = TextPrimary) }
        Spacer(Modifier.width(6.dp))
        Button(onClick = onAction, enabled = enabled, shape = MaterialTheme.shapes.small, colors = ButtonDefaults.buttonColors(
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
        Box(Modifier.size(76.dp).background(Fill, CircleShape), Alignment.Center) {
            Icon(icon, null, tint = TextSecondary, modifier = Modifier.size(34.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        if (actionLabel.isNotEmpty()) Button(onClick = onAction, shape = MaterialTheme.shapes.small) { Text(actionLabel) }
        extra()
    }
}

private class SheetExit(val open: Boolean, val closed: () -> Unit)
private val LocalSheetExit = compositionLocalOf<SheetExit?> { null }

/**
 * Shows [content] while [value] is set, and keeps it just long enough to slide away afterwards. Without this,
 * a sheet that closes because of a choice made inside it vanishes in a single frame.
 * Everything in [content] has to be built on [AppSheet].
 */
@Composable
internal fun <T : Any> SheetHost(value: T?, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    SideEffect { if (value != null) last = value }
    val open = value != null
    val exit = remember(open) { SheetExit(open) { last = null } }
    val current = value ?: last ?: return
    CompositionLocalProvider(LocalSheetExit provides exit) { content(current) }
}

/** Follows the finger when pulled down, and leaves the same way when its [SheetHost] closes it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val exit = LocalSheetExit.current
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(exit) {
        if (exit == null) return@LaunchedEffect
        if (!exit.open) {
            leaving = true
            // A drag may interrupt the animation. The choice has been made, so the sheet still has to go.
            try { state.hide() } finally { exit.closed() }
        } else if (leaving) {
            // Opened again before it was gone.
            leaving = false
            state.show()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = BackgroundElevated, sheetState = state, content = content)
}

@Composable
fun ActionSheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AppSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(title, color = TextPrimary, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            content()
        }
    }
}

@Composable
internal fun SettingSwitch(icon: ImageVector, label: String, checked: Boolean, detail: String = "",
                           enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)
        .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TextPrimary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        SwitchIndicator(checked, enabled)
    }
}

/** The containing row owns the single accessible switch and its full touch target. */
@Composable
internal fun SwitchIndicator(checked: Boolean, enabled: Boolean) {
    val track by animateColorAsState(if (checked) Accent else BorderStrong.copy(.55f), label = "switch track")
    val offset by animateDpAsState(if (checked) 18.dp else 0.dp, label = "switch thumb")
    Box(Modifier.size(44.dp, 26.dp).background(if (enabled) track else track.copy(.22f), CircleShape).padding(2.dp)) {
        Box(Modifier.offset(x = offset).size(22.dp).background(PureWhite.copy(if (enabled) 1f else .5f), CircleShape))
    }
}

@Composable
internal fun SettingsGroup(title: String, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Surface, posterShape).padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = TextSecondary,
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
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
        ToolButton(AppIcons.Back, "返回", action = onBack)
        Text(title, modifier = Modifier.align(Alignment.Center).padding(horizontal = 48.dp),
            style = MaterialTheme.typography.titleMedium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
