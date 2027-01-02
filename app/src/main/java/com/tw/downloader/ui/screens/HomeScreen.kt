package com.tw.downloader.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.model.FeedRange
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.HomeFeed
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlin.math.abs

private val homeTabs = listOf(FeedRange.DAILY, FeedRange.FOR_YOU)

internal class HomeChrome(
    val paused: Boolean,
    val feed: HomeFeed,
    val fullscreen: (Boolean) -> Unit,
    /** Opacity of the picture while a newly chosen channel appears. Read it only while drawing. */
    val entrance: () -> Float,
    val header: @Composable () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(vm: WaterfallViewModel, active: Boolean, onRefresh: () -> Unit, onSearch: () -> Unit,
                        onDiscover: () -> Unit, fullscreen: Boolean, setFullscreen: (Boolean) -> Unit) {
    val channel = vm.home
    val pager = channel.pager
    val timeline = channel.timeline
    val generation = timeline.generation
    val view = LocalView.current
    // Lives outside the channel's key, so the indicator can travel while the player below is replaced.
    val tabAt = animateFloatAsState(homeTabs.indexOf(channel.range).coerceAtLeast(0).toFloat(),
        spring(dampingRatio = .8f, stiffness = 460f), label = "频道指示条")
    val header: @Composable () -> Unit = {
        HomeHeader(channel.range, { tabAt.value }, vm::chooseHome, onRefresh, onSearch)
    }
    val loaded = channel.items
    val ranked = channel.ranked
    val videos = remember(channel, generation, loaded, ranked) { timeline.resolve(loaded, ranked) }
    LaunchedEffect(channel, videos, generation) {
        if (timeline.generation == generation) timeline.rememberOrder(videos)
    }
    val seen = remember { arrayOf(channel.range to generation) }
    val bottom = if (fullscreen) Modifier else Modifier.windowInsetsPadding(
        WindowInsets.navigationBars.add(WindowInsets(bottom = barHeight)).only(WindowInsetsSides.Bottom))
    Box(Modifier.fillMaxSize().background(Color.Black).then(bottom)) {
        if (videos.isNotEmpty()) {
            key(channel.range, generation) {
                val start = remember { videos.indexOfFirst { it.id == timeline.currentId }.coerceAtLeast(0) }
                // Only a change made on this page fades in. Returning to the tab already has its own transition.
                val entrance = remember { Animatable(if (seen[0] == channel.range to generation) 1f else 0f) }
                LaunchedEffect(Unit) {
                    seen[0] = channel.range to generation
                    entrance.animateTo(1f, tween(260))
                }
                val pull = rememberPullToRefreshState()
                // Pulling down on the first video asks for a new batch. Full screen has no header to pull it out of.
                PullToRefreshBox(isRefreshing = pager.loading && !fullscreen, onRefresh = {
                    if (!fullscreen) {
                        view.haptic(Haptic.TAP)
                        onRefresh()
                    }
                }, modifier = Modifier.fillMaxSize(), state = pull, indicator = {
                    PullToRefreshDefaults.Indicator(state = pull, isRefreshing = pager.loading && !fullscreen,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 54.dp),
                        containerColor = Color(0xFF26262B), color = PureWhite)
                }) {
                    PlayerScreen(videos, start, vm, onBack = onDiscover,
                        home = HomeChrome(!active, channel, setFullscreen, { entrance.value }, header),
                        onNeedMore = { if (active) pager.more() })
                }
            }
        } else {
            TwTheme(AppTheme.NIGHT) {
                Column(Modifier.fillMaxSize()) {
                    header()
                    when {
                        pager.loading || pager.loadingMore -> PlaybackSkeleton(Modifier.fillMaxWidth().weight(1f))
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
private fun HomeHeader(active: FeedRange, at: () -> Float, choose: (FeedRange) -> Unit, refresh: () -> Unit, search: () -> Unit) {
    val view = LocalView.current
    val spots = remember { mutableStateMapOf<Int, TabSpot>() }
    VideoHeader {
        ToolButton(AppIcons.Refresh, "换一批", PureWhite) { view.haptic(Haptic.TAP); refresh() }
        Row(Modifier.weight(1f).selectableGroup().drawBehind { tabIndicator(spots, at(), PureWhite) },
            horizontalArrangement = Arrangement.Center) {
            homeTabs.forEachIndexed { index, range ->
                val selected = active == range
                Box(Modifier
                    .onPlaced { spots[index] = TabSpot(it.positionInParent().x + it.size.width / 2f, it.size.width.toFloat()) }
                    .selectable(selected, remember { MutableInteractionSource() }, null, role = Role.Tab) {
                        if (!selected) view.haptic(Haptic.TICK)
                        choose(range)
                    }
                    .widthIn(min = 62.dp).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center) {
                    Text(range.label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 17.sp, maxLines = 1,
                        style = MaterialTheme.typography.titleMedium.copy(shadow = Shadow(Color.Black.copy(.5f), blurRadius = 6f)),
                        color = PureWhite, modifier = Modifier.graphicsLayer {
                            val near = (1f - abs(index - at())).coerceIn(0f, 1f)
                            alpha = mix(.72f, 1f, near)
                            scaleX = mix(1f, 1.07f, near)
                            scaleY = scaleX
                        })
                }
            }
        }
        ToolButton(AppIcons.Search, "全局搜索", PureWhite, action = search)
    }
}
