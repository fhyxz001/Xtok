package com.tw.downloader.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.R
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils

/**
 * Authentic chromatic Douyin / TikTok music-note logo vector (cyan + red + white).
 */
@Composable
fun DouyinLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    Image(
        painter = painterResource(R.drawable.ic_dy_logo),
        contentDescription = "抖音风格标志",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

enum class MainTab(
    val route: String,
    val label: String,
    @DrawableRes val selectedIconRes: Int,
    @DrawableRes val unselectedIconRes: Int,
) {
    DISCOVER("waterfall", "发现", R.drawable.ic_dy_tab_discover_on, R.drawable.ic_dy_tab_discover_off),
    LOCAL("local", "本地", R.drawable.ic_dy_tab_local_on, R.drawable.ic_dy_tab_local_off),
    NAS("nas", "NAS", R.drawable.ic_dy_tab_nas_on, R.drawable.ic_dy_tab_nas_off),
    MANAGER("manager", "管理", R.drawable.ic_dy_tab_manager_on, R.drawable.ic_dy_tab_manager_off),
}

@Composable
fun DouyinBottomBar(
    currentRoute: String,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(DouyinGradients.bottomBarFade),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, BorderStrong.copy(alpha = 0.25f), Color.Transparent),
                        ),
                    ),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MainTab.entries.forEach { tab ->
                    val selected = currentRoute == tab.route
                    val interactionSource = remember { MutableInteractionSource() }
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.1f else 0.96f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "tabIconScale",
                    )
                    val indicatorWidth by animateDpAsState(
                        targetValue = if (selected) 16.dp else 0.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "tabIndicatorW",
                    )
                    val labelColor by animateColorAsState(
                        targetValue = if (selected) PureWhite else TextSecondary,
                        animationSpec = tween(220, easing = DouyinEaseOut),
                        label = "tabLabelColor",
                    )
                    val iconTint by animateColorAsState(
                        targetValue = if (selected) PureWhite else TextSecondary.copy(alpha = 0.8f),
                        animationSpec = tween(220, easing = DouyinEaseOut),
                        label = "tabIconTint",
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .pressScale(interactionSource, targetScale = 0.88f)
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                            ) { onSelect(tab) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            painter = painterResource(if (selected) tab.selectedIconRes else tab.unselectedIconRes),
                            contentDescription = tab.label,
                            tint = iconTint,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = labelColor,
                        )
                        Spacer(Modifier.height(2.dp))
                        Box(
                            modifier = Modifier
                                .height(2.5.dp)
                                .width(indicatorWidth)
                                .clip(RoundedCornerShape(50))
                                .background(DouyinGradients.neon),
                        )
                    }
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
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.09f))
            .border(0.5.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(50))
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_dy_search),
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
        AnimatedVisibility(
            visible = query.isNotEmpty(),
            enter = fadeIn(tween(150)) + scaleIn(tween(150)),
            exit = fadeOut(tween(120)) + scaleOut(tween(120)),
        ) {
            Row {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .bounceClickable(onClick = onClear),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_dy_close),
                        contentDescription = "清空",
                        tint = PureWhite,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun IconCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    backgroundColor: Color = Color.White.copy(alpha = 0.08f),
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val bg by animateColorAsState(
        targetValue = if (enabled) backgroundColor else FillSubtle,
        animationSpec = tween(200),
        label = "iconBtnBg",
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .bounceClickable(enabled = enabled, pressedScale = 0.88f, onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
fun LikeButton(liked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconCircleButton(
        modifier = modifier,
        onClick = onClick,
        size = 32.dp,
        backgroundColor = Color.Black.copy(alpha = 0.46f),
    ) {
        Icon(
            painter = painterResource(if (liked) R.drawable.ic_dy_heart_filled else R.drawable.ic_dy_heart_outline),
            contentDescription = if (liked) "取消点赞" else "点赞",
            tint = if (liked) Accent else PureWhite,
            modifier = Modifier.size(19.dp),
        )
    }
}

@Composable
fun FilterChipPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    val bgColor by animateColorAsState(
        targetValue = if (active) Accent.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.06f),
        animationSpec = tween(200, easing = DouyinEaseOut),
        label = "chipBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (active) Accent.copy(alpha = 0.72f) else Color.Transparent,
        animationSpec = tween(200, easing = DouyinEaseOut),
        label = "chipBorder",
    )
    val textColor by animateColorAsState(
        targetValue = if (active) PureWhite else TextSecondary,
        animationSpec = tween(200, easing = DouyinEaseOut),
        label = "chipText",
    )
    Row(
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(50))
            .background(bgColor)
            .border(width = 0.8.dp, color = borderColor, shape = RoundedCornerShape(50))
            .bounceClickable(pressedScale = 0.93f, onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        leadingContent?.invoke()
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
fun RankBadge(rank: Int, modifier: Modifier = Modifier) {
    val bgBrush = when (rank) {
        1 -> DouyinGradients.warmRank1
        2 -> DouyinGradients.warmRank2
        3 -> DouyinGradients.warmRank3
        else -> Brush.linearGradient(
            listOf(Color.Black.copy(alpha = 0.56f), Color.Black.copy(alpha = 0.56f)),
        )
    }
    val textColor = if (rank == 3) Background else PureWhite
    Box(
        modifier = modifier
            .height(19.dp)
            .widthIn(min = 19.dp)
            .clip(RoundedCornerShape(50))
            .background(bgBrush)
            .padding(horizontal = 5.5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = rank.toString(),
            fontSize = 10.sp,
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
            .height(19.dp)
            .clip(RoundedCornerShape(50))
            .background(backgroundColor)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 9.5.sp,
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
            .padding(horizontal = 14.dp, vertical = 12.dp),
        shape = RoundedCornerShape(50),
        color = Color(0xEC181822),
        border = androidx.compose.foundation.BorderStroke(
            width = 0.8.dp,
            brush = Brush.horizontalGradient(
                listOf(AccentCyan.copy(alpha = 0.25f), BorderStrong, Accent.copy(alpha = 0.35f)),
            ),
        ),
        shadowElevation = 14.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .height(24.dp)
                    .widthIn(min = 24.dp)
                    .clip(CircleShape)
                    .background(DouyinGradients.brand)
                    .padding(horizontal = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    selectedCount.toString(),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = PureWhite,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                "取消",
                fontSize = 13.sp,
                color = TextSecondary,
                modifier = Modifier
                    .bounceClickable(onClick = onCancel)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            if (extraActionLabel != null && onExtraAction != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    extraActionLabel,
                    fontSize = 12.sp,
                    color = AccentCyan,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .bounceClickable(onClick = onExtraAction)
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
                    .bounceClickable(onClick = onToggleAll)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (primaryEnabled) {
                            if (primaryColor == Accent) DouyinGradients.brand
                            else Brush.linearGradient(listOf(primaryColor, primaryColor.copy(alpha = 0.8f)))
                        } else Brush.linearGradient(
                            listOf(primaryColor.copy(alpha = 0.32f), primaryColor.copy(alpha = 0.32f)),
                        ),
                    )
                    .bounceClickable(enabled = primaryEnabled, pressedScale = 0.94f, onClick = onPrimary)
                    .padding(horizontal = 16.dp),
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
