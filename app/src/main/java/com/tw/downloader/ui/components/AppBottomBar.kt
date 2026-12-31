package com.tw.downloader.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
                val color by animateColorAsState(if (selected) ink else ink.copy(.62f), label = "navigation")
                Box(
                    Modifier.weight(1f).fillMaxHeight().selectable(selected, role = Role.Tab) { onSelect(tab) }.then(status),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        BadgedBox(badge = {
                            if (isDownload && failures > 0) Badge(
                                modifier = Modifier.clearAndSetSemantics { },
                                containerColor = Heart, contentColor = OnAccent,
                            ) {
                                Text(if (failures > 99) "99+" else failures.toString(), style = MaterialTheme.typography.labelSmall)
                            }
                        }) {
                            Icon(
                                when (tab) {
                                    MainTab.HOME -> AppIcons.Home
                                    MainTab.DISCOVER -> AppIcons.Discover
                                    MainTab.DOWNLOADS -> AppIcons.Download
                                    MainTab.LOCAL -> AppIcons.Local
                                    MainTab.MANAGER -> AppIcons.Profile
                                },
                                contentDescription = null,
                                tint = color,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(tab.label, color = color, style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                    }
                    if (isDownload && percent != null) LinearProgressIndicator(
                        progress = { percent / 100f },
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp)
                            .size(34.dp, 2.dp).clearAndSetSemantics { },
                        color = if (background == VideoBarBg) Cyan else Heart,
                        trackColor = ink.copy(alpha = .24f), gapSize = 0.dp, drawStopIndicator = {},
                    )
                }
            }
        }
        if (!immersive) HorizontalDivider(thickness = .5.dp, color = ink.copy(alpha = .1f))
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
