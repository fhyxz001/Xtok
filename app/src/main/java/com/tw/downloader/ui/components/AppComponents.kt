package com.tw.downloader.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils

/**
 * Chromatic dual-offset play glyph matching reference project AppLayout.vue.
 */
@Composable
fun DouyinLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 28f
        val sy = this.size.height / 28f

        fun playPath(dx: Float, dy: Float): Path = Path().apply {
            moveTo((8.5f + dx) * sx, (5.2f + dy) * sy)
            lineTo((22f + dx) * sx, (14f + dy) * sy)
            lineTo((8.5f + dx) * sx, (22.8f + dy) * sy)
            close()
        }

        drawPath(playPath(-1.3f, -1f), color = AccentCyan)
        drawPath(playPath(1.3f, 1f), color = Accent)
        drawPath(playPath(0f, 0f), color = PureWhite)
    }
}

enum class MainTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    DISCOVER("waterfall", "发现", Icons.Rounded.Explore, Icons.Outlined.Explore),
    LOCAL("local", "本地", Icons.Rounded.Movie, Icons.Outlined.Movie),
    NAS("nas", "NAS", Icons.Rounded.Storage, Icons.Outlined.Storage),
    MANAGER("manager", "管理", Icons.Rounded.Tune, Icons.Outlined.Tune),
}

@Composable
fun DouyinBottomBar(
    currentRoute: String,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Background)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(Border)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(54.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable { onSelect(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                        contentDescription = tab.label,
                        tint = if (selected) PureWhite else TextSecondary,
                        modifier = Modifier.size(21.dp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tab.label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) PureWhite else TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
fun DouyinSearchBar(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onSubmit: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Fill)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Search,
            contentDescription = "搜索",
            tint = TextSecondary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(placeholder, fontSize = 13.sp, color = TextTertiary, maxLines = 1)
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 13.5.sp, color = PureWhite),
                cursorBrush = SolidColor(Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit?.invoke() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Outlined.Close,
                contentDescription = "清空",
                tint = TextSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .clickable(onClick = onClear),
            )
        }
    }
}

@Composable
fun IconCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    backgroundColor: Color = Fill,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(if (enabled) backgroundColor else FillSubtle)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
fun FilterChipPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) Accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(
                width = 0.75.dp,
                color = if (active) Accent.copy(alpha = 0.6f) else BorderStrong,
                shape = RoundedCornerShape(6.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        leadingContent?.invoke()
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            color = if (active) PureWhite else TextSecondary,
            maxLines = 1,
        )
    }
}

@Composable
fun RankBadge(rank: Int, modifier: Modifier = Modifier) {
    val bgColor = when (rank) {
        1 -> Accent
        2 -> Orange
        3 -> Amber
        else -> Color.Black.copy(alpha = 0.56f)
    }
    val textColor = if (rank == 3) Background else PureWhite
    Box(
        modifier = modifier
            .height(20.dp)
            .widthIn(min = 20.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(bgColor)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = rank.toString(),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = textColor,
        )
    }
}

@Composable
fun StatusPillBadge(
    text: String,
    backgroundColor: Color,
    textColor: Color = PureWhite,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(20.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(backgroundColor)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
fun FloatingSelectionDock(
    selectedCount: Int,
    allSelected: Boolean,
    primaryLabel: String,
    primaryEnabled: Boolean,
    onCancel: () -> Unit,
    onToggleAll: () -> Unit,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    extraActionLabel: String? = null,
    onExtraAction: (() -> Unit)? = null,
    primaryColor: Color = Accent,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        shape = RoundedCornerShape(12.dp),
        color = Surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, BorderStrong),
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .height(20.dp)
                    .widthIn(min = 20.dp)
                    .clip(CircleShape)
                    .background(Accent)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    selectedCount.toString(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = PureWhite,
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "取消",
                fontSize = 13.sp,
                color = TextSecondary,
                modifier = Modifier
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            if (extraActionLabel != null && onExtraAction != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    extraActionLabel,
                    fontSize = 12.5.sp,
                    color = TextPrimary,
                    modifier = Modifier
                        .clickable(onClick = onExtraAction)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                if (allSelected) "取消全选" else "全选",
                fontSize = 13.sp,
                color = PureWhite,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable(onClick = onToggleAll)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (primaryEnabled) primaryColor else primaryColor.copy(alpha = 0.35f))
                    .clickable(enabled = primaryEnabled, onClick = onPrimary)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    primaryLabel,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (primaryEnabled) PureWhite else PureWhite.copy(alpha = 0.6f),
                )
            }
        }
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
