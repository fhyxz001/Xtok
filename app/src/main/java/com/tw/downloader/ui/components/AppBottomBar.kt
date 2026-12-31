package com.tw.downloader.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.tw.downloader.R
import com.tw.downloader.ui.theme.*

internal val barHeight = 54.dp
private val downloadFrame = RoundedCornerShape(7.dp)

enum class MainTab(val route: String, val label: String) {
    HOME("home", "首页"), DISCOVER("waterfall", "发现"),
    DOWNLOADS("downloads", "下载"), LOCAL("local", "本地"), MANAGER("manager", "我"),
}

@Composable
fun AppBottomBar(currentRoute: String, downloadProgress: Int?, failures: Int, onSelect: (MainTab) -> Unit) {
    val immersive = currentRoute == MainTab.HOME.route
    val background = if (immersive) PlayerBg else BottomBarBg
    val ink = if (immersive) PureWhite else TextPrimary
    Box(Modifier.fillMaxWidth().background(background).navigationBarsPadding()
        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().height(barHeight).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
            MainTab.entries.forEach { tab ->
                val selected = currentRoute == tab.route || (currentRoute == "nas" && tab == MainTab.LOCAL)
                val isDownload = tab == MainTab.DOWNLOADS
                val color by animateColorAsState(if (selected) ink else ink.copy(alpha = .68f), label = "navigation")
                val status = if (isDownload && failures > 0) Modifier.semantics {
                    stateDescription = "$failures 个失败任务"
                } else Modifier
                Box(
                    Modifier.weight(1f).fillMaxHeight().selectable(selected, role = Role.Tab) { onSelect(tab) }.then(status),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isDownload) {
                        DownloadTabIcon(tab.label, selected, color, background, downloadProgress, failures,
                            progressColor = if (immersive || background == Color.Black) Cyan else Heart)
                    } else Text(tab.label, color = color, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                }
            }
        }
        HorizontalDivider(color = ink.copy(alpha = .12f), modifier = Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun DownloadTabIcon(
    label: String, selected: Boolean, ink: Color, background: Color, progress: Int?, failures: Int, progressColor: Color,
) {
    val percent = progress?.coerceIn(0, 100)
    val fill by animateColorAsState(if (selected) ink else Color.Transparent, label = "download frame")
    val glyph by animateColorAsState(if (selected) background else ink, label = "download icon")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        BadgedBox(badge = {
            if (failures > 0) Badge(
                modifier = Modifier.clearAndSetSemantics { }, containerColor = Heart, contentColor = Color.Black,
            ) {
                Text(if (failures > 99) "99+" else failures.toString(), style = MaterialTheme.typography.labelSmall)
            }
        }) {
            Box(Modifier.size(34.dp, 23.dp).background(fill, downloadFrame).border(1.5.dp, ink, downloadFrame),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_tab_download), null, Modifier.size(18.dp), tint = glyph)
            }
        }
        Box(Modifier.size(width = 34.dp, height = 5.dp), contentAlignment = Alignment.Center) {
            if (percent != null) LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp).clearAndSetSemantics { },
                color = progressColor,
                trackColor = ink.copy(alpha = .24f),
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
        Text(if (percent == null) label else "$label $percent%", color = ink,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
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
