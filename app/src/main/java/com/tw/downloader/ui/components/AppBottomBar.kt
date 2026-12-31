package com.tw.downloader.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.tw.downloader.ui.theme.*

internal val barHeight = 50.dp
private val downloadFrame = RoundedCornerShape(9.dp)

enum class MainTab(val route: String, val label: String) {
    HOME("home", "首页"), DISCOVER("waterfall", "发现"),
    DOWNLOADS("downloads", "下载"), LOCAL("local", "本地"), MANAGER("manager", "我"),
}

@Composable
fun AppBottomBar(currentRoute: String, downloadProgress: Int?, failures: Int, onSelect: (MainTab) -> Unit) {
    val immersive = currentRoute == MainTab.HOME.route
    val background = if (immersive) VideoBarBg else BottomBarBg
    val ink = if (immersive) PureWhite else TextPrimary
    val percent = downloadProgress?.coerceIn(0, 100)
    Box(Modifier.fillMaxWidth().background(background).navigationBarsPadding()
        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().height(barHeight).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            MainTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route || (currentRoute == "nas" && tab == MainTab.LOCAL)
                val isDownload = tab == MainTab.DOWNLOADS
                val status = if (isDownload) Modifier.semantics {
                    contentDescription = tab.label
                    val feedback = listOfNotNull(percent?.let { "下载进度 $it%" },
                        if (failures > 0) "$failures 个失败任务" else null)
                    if (feedback.isNotEmpty()) stateDescription = feedback.joinToString("，")
                } else Modifier
                Box(
                    Modifier.weight(1f).fillMaxHeight().selectable(selected, role = Role.Tab) { onSelect(tab) }.then(status),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isDownload) {
                        DownloadTabIcon(selected, ink, background, failures)
                        if (percent != null) LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                                .size(34.dp, 2.dp).clearAndSetSemantics { },
                            color = if (background == VideoBarBg) Cyan else Heart,
                            trackColor = ink.copy(alpha = .24f), gapSize = 0.dp, drawStopIndicator = {},
                        )
                    } else {
                        val color by animateColorAsState(if (selected) ink else ink.copy(.62f), label = "navigation")
                        Text(tab.label, color = color, style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
        if (!immersive) HorizontalDivider(thickness = .5.dp, color = ink.copy(alpha = .1f))
    }
}

@Composable
private fun DownloadTabIcon(selected: Boolean, ink: Color, background: Color, failures: Int) {
    BadgedBox(badge = {
        if (failures > 0) Badge(
            modifier = Modifier.clearAndSetSemantics { }, containerColor = Heart, contentColor = OnAccent,
        ) {
            Text(if (failures > 99) "99+" else failures.toString(), style = MaterialTheme.typography.labelSmall)
        }
    }) {
        Box(Modifier.size(36.dp, 29.dp).background(if (selected) ink else background, downloadFrame)
            .border(3.dp, ink, downloadFrame), contentAlignment = Alignment.Center) {
            val glyph = if (selected) background else ink
            Box(Modifier.size(16.dp, 3.dp).background(glyph, RoundedCornerShape(1.dp)))
            Box(Modifier.size(3.dp, 16.dp).background(glyph, RoundedCornerShape(1.dp)))
        }
    }
}

@Preview(name = "Bottom bar states", widthDp = 360, showBackground = true)
@Composable
private fun BottomBarPreview() {
    Column {
        TwTheme {
            AppBottomBar(MainTab.HOME.route, null, 0) {}
            AppBottomBar(MainTab.DOWNLOADS.route, 42, 2) {}
        }
        TwTheme(AppTheme.LIGHT) {
            AppBottomBar(MainTab.DISCOVER.route, 99, 120) {}
        }
    }
}
