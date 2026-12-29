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
import com.tw.downloader.viewmodel.FeedFilters
import com.tw.downloader.viewmodel.WaterfallViewModel

internal class HomeChrome(
    val paused: Boolean,
    val onPage: (String) -> Unit,
    val onSwipe: (Int) -> Unit,
    val fullscreen: (Boolean) -> Unit,
    val header: @Composable () -> Unit,
)

@Composable
internal fun HomeScreen(vm: WaterfallViewModel, active: Boolean, onMenu: () -> Unit, onSearch: () -> Unit,
                        onDiscover: () -> Unit, fullscreen: Boolean, setFullscreen: (Boolean) -> Unit) {
    val timeline = vm.home
    val generation = timeline.generation
    val channel = when {
        timeline.following -> 0
        vm.currentRange == FeedRange.FOR_YOU -> 2
        else -> 1
    }
    fun switch(index: Int) {
        if (index !in 0..2) return
        if (index == channel) {
            if (!vm.loading) vm.loadData()
            return
        }
        timeline.reset(onlyFollowing = index == 0)
        if (index != 0) vm.changeRange(if (index == 2) FeedRange.FOR_YOU else FeedRange.DAILY)
    }
    val header: @Composable () -> Unit = {
        HomeHeader(channel, if (channel == 1) vm.currentRange.label else "热门", ::switch, onMenu, onSearch)
    }
    val loaded = vm.items
    val ranked = vm.visibleItems
    val videos = remember(generation, loaded, ranked, vm.loading) {
        if (vm.loading) emptyList() else timeline.resolve(loaded, ranked)
    }
    LaunchedEffect(videos, generation) { if (timeline.generation == generation && !vm.loading) timeline.rememberOrder(videos) }
    val bottom = if (fullscreen) Modifier else Modifier.windowInsetsPadding(
        WindowInsets.navigationBars.add(WindowInsets(bottom = barHeight)).only(WindowInsetsSides.Bottom))
    Box(Modifier.fillMaxSize().background(Color.Black).then(bottom)) {
        if (videos.isNotEmpty()) {
            key(generation) {
                val start = remember { videos.indexOfFirst { it.id == timeline.currentId }.coerceAtLeast(0) }
                PlayerScreen(videos, start, vm, onBack = onDiscover,
                    home = HomeChrome(!active, { timeline.currentId = it }, { switch(channel + it) }, setFullscreen, header),
                    onNeedMore = { if (active && !timeline.following) vm.loadMore() })
            }
        } else {
            TwTheme(AppTheme.NIGHT) {
                Column(Modifier.fillMaxSize()) {
                    header()
                    when {
                        vm.loading || vm.loadingMore -> Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingPulse() }
                        vm.loadError.isNotEmpty() -> EmptyPanel(Icons.Rounded.CloudOff, "视频暂时加载失败",
                            vm.loadError, "重新加载", vm::loadData) { TextButton(onClick = onDiscover) { Text("去发现切换来源") } }
                        timeline.following -> EmptyPanel(Icons.Rounded.PersonAdd, "暂无关注动态",
                            if (vm.follows.isEmpty()) "点击视频右侧头像下的＋，关注喜欢的作者。" else "当前已加载的内容中还没有关注作者的视频。",
                            "去看推荐", { switch(2) }) {
                            if (vm.hasNext && vm.follows.isNotEmpty()) TextButton(onClick = { vm.loadMore(true) }) { Text("查找更多") }
                        }
                        else -> EmptyPanel(Icons.Rounded.VideoLibrary, "暂时没有新视频", "可以切换频道，或去发现看看其他来源。",
                            if (vm.hasNext) "继续加载" else "刷新", { if (vm.hasNext) vm.loadMore(true) else vm.loadData() }) {
                            if (vm.filters != FeedFilters()) TextButton(onClick = { vm.applyFilters(FeedFilters()) }) { Text("清空筛选") }
                            TextButton(onClick = onDiscover) { Text("打开发现") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeader(active: Int, hot: String, choose: (Int) -> Unit, menu: () -> Unit, search: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.58f), Color.Transparent)))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolButton(Icons.Rounded.Menu, "打开菜单", PureWhite, action = menu)
        Row(Modifier.weight(1f).selectableGroup(), horizontalArrangement = Arrangement.Center) {
            listOf("关注", hot, "推荐").forEachIndexed { index, label ->
                val selected = active == index
                Column(Modifier.selectable(selected, role = Role.Tab) { choose(index) }.widthIn(min = 52.dp)
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Text(label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = if (selected) 19.sp else 16.sp, maxLines = 1,
                        style = MaterialTheme.typography.titleMedium.copy(shadow = Shadow(Color.Black.copy(.5f), blurRadius = 6f)),
                        color = PureWhite.copy(if (selected) 1f else .74f))
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.width(22.dp).height(3.dp).background(if (selected) PureWhite else Color.Transparent, CircleShape))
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
