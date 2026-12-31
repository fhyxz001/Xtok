package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.model.FeedRange
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.HomeFeed
import com.tw.downloader.viewmodel.WaterfallViewModel

internal class HomeChrome(
    val paused: Boolean,
    val feed: HomeFeed,
    val fullscreen: (Boolean) -> Unit,
    val header: @Composable () -> Unit,
)

@Composable
internal fun HomeScreen(vm: WaterfallViewModel, active: Boolean, onMenu: () -> Unit, onSearch: () -> Unit,
                        onDiscover: () -> Unit, fullscreen: Boolean, setFullscreen: (Boolean) -> Unit) {
    val channel = vm.home
    val pager = channel.pager
    val timeline = channel.timeline
    val generation = timeline.generation
    val header: @Composable () -> Unit = {
        HomeHeader(channel.range, vm::chooseHome, onMenu, onSearch)
    }
    val loaded = channel.items
    val ranked = channel.ranked
    val videos = remember(channel, generation, loaded, ranked, pager.loading) {
        if (pager.loading) emptyList() else timeline.resolve(loaded, ranked)
    }
    LaunchedEffect(channel, videos, generation) {
        if (timeline.generation == generation && !pager.loading) timeline.rememberOrder(videos)
    }
    val bottom = if (fullscreen) Modifier else Modifier.windowInsetsPadding(
        WindowInsets.navigationBars.add(WindowInsets(bottom = barHeight)).only(WindowInsetsSides.Bottom))
    Box(Modifier.fillMaxSize().background(Color.Black).then(bottom)) {
        if (videos.isNotEmpty()) {
            key(channel.range, generation) {
                val start = remember { videos.indexOfFirst { it.id == timeline.currentId }.coerceAtLeast(0) }
                PlayerScreen(videos, start, vm, onBack = onDiscover,
                    home = HomeChrome(!active, channel, setFullscreen, header),
                    onNeedMore = { if (active) pager.more() })
            }
        } else {
            TwTheme(AppTheme.NIGHT) {
                Column(Modifier.fillMaxSize()) {
                    header()
                    when {
                        pager.loading || pager.loadingMore -> Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingPulse() }
                        pager.loadError.isNotEmpty() -> EmptyPanel(Icons.Rounded.CloudOff, "视频暂时加载失败",
                            pager.loadError, "重新加载", channel::refresh) { TextButton(onClick = onDiscover) { Text("浏览其他来源") } }
                        else -> EmptyPanel(Icons.Rounded.VideoLibrary, "暂时没有新视频", "可以切换频道，或去发现看看其他来源。",
                            if (pager.hasNext) "继续加载" else "刷新", { if (pager.hasNext) pager.more(true) else channel.refresh() }) {
                            TextButton(onClick = onDiscover) { Text("打开发现") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(active: FeedRange, choose: (FeedRange) -> Unit, menu: () -> Unit, search: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.58f), Color.Transparent)))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolButton(Icons.Rounded.Menu, "打开菜单", PureWhite, action = menu)
        Row(Modifier.weight(1f).selectableGroup(), horizontalArrangement = Arrangement.Center) {
            listOf(FeedRange.DAILY to "热门", FeedRange.FOR_YOU to "推荐").forEach { (range, label) ->
                val selected = active == range
                Column(Modifier.selectable(selected, role = Role.Tab) { choose(range) }.widthIn(min = 56.dp)
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = if (selected) 18.sp else 16.sp, maxLines = 1,
                        style = MaterialTheme.typography.titleMedium.copy(shadow = Shadow(Color.Black.copy(.5f), blurRadius = 6f)),
                        color = PureWhite.copy(if (selected) 1f else .74f))
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.width(20.dp).height(2.5.dp).background(if (selected) PureWhite else Color.Transparent, CircleShape))
                }
            }
        }
        ToolButton(Icons.Rounded.Search, "全局搜索", PureWhite, action = search)
    }
}

@Composable
private fun LoadingPulse() {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "双点加载")
    val distance by transition.animateFloat(-9f, 9f, androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(480), androidx.compose.animation.core.RepeatMode.Reverse), label = "交错")
    Box(contentAlignment = Alignment.Center) {
        Box(Modifier.offset(x = distance.dp).size(13.dp).background(Cyan, CircleShape))
        Box(Modifier.offset(x = (-distance).dp).size(13.dp).background(Heart.copy(.94f), CircleShape))
    }
}
