package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.*
import com.tw.downloader.data.repository.DiscoverySource
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.DownloadStage
import com.tw.downloader.viewmodel.FeedFilters
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaterfallScreen(vm: WaterfallViewModel, onSearch: () -> Unit,
                    onIdolPlayer: (List<MediaItem>, Int) -> Unit,
                    onNavigateToPlayer: (List<MediaItem>, Int) -> Unit) {
    val source = vm.discovery.source
    val pages = rememberSaveableStateHolder()
    LaunchedEffect(vm, source) { vm.ensureDiscovery() }
    pages.SaveableStateProvider(source.name) {
        if (source == DiscoverySource.PEKTINO) {
            PrimaryFeed(vm, onSearch, onNavigateToPlayer)
        } else AlternativeSources(vm, onSearch, onIdolPlayer)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrimaryFeed(vm: WaterfallViewModel, onSearch: () -> Unit,
                        onNavigateToPlayer: (List<MediaItem>, Int) -> Unit) {
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val searching = vm.searchQuery.isNotBlank()
    var filtering by remember { mutableStateOf(false) }
    var menuId by remember { mutableStateOf<String?>(null) }
    val videos = vm.visibleItems
    val filters = vm.filters
    val filtered = filters != FeedFilters()
    val selecting = vm.selectMode
    val query = vm.searchQuery
    val range = vm.currentRange
    val spotlight = !searching && !filtered && !selecting
    val nearEnd by remember { derivedStateOf {
        val layout = grid.layoutInfo
        layout.totalItemsCount > 0 && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 5
    } }
    val showTop by remember { derivedStateOf { grid.firstVisibleItemIndex > 5 } }
    LaunchedEffect(nearEnd, videos.size, vm.loading, vm.hasNext, query, selecting) {
        if (nearEnd && videos.isNotEmpty() && !selecting && query.isBlank()) vm.loadMore()
    }
    LaunchedEffect(videos.size, selecting, query.isBlank()) { vm.refillIfNeeded() }
    val heads = remember(videos) { videos.take(4).map { it.toVideoEntry() } }
    DisposableEffect(vm) { onDispose { vm.stopPrefetch() } }
    LaunchedEffect(heads, vm.loading, grid.isScrollInProgress, query) {
        if (grid.isScrollInProgress || vm.loading || query.isNotBlank() || heads.isEmpty()) vm.stopPrefetch()
        else if (grid.firstVisibleItemIndex == 0) {
            kotlinx.coroutines.delay(400)
            vm.prefetchVideos(heads)
        }
    }
    // Retain a change token across navigation, not the search text in saved instance state.
    val scrollKey = listOf(range, filters, query).hashCode()
    var previous by rememberSaveable { mutableIntStateOf(scrollKey) }
    LaunchedEffect(scrollKey) {
        if (previous != scrollKey) grid.scrollToItem(0)
        previous = scrollKey
    }
    LaunchedEffect(grid.isScrollInProgress) { if (grid.isScrollInProgress) focus.clearFocus() }
    fun closeSearch() { vm.updateSearchQuery("") }
    fun refresh() { if (!selecting && !vm.loading) vm.loadData() }
    BackHandler(enabled = selecting || searching) { if (selecting) vm.clearSelection() else closeSearch() }

    if (filtering) FilterSheet(filters, range, onDismiss = { filtering = false }) {
        vm.applyFilters(it)
        filtering = false
    }
    menuId?.let { id ->
        vm.items.find { it.id == id }?.let { item -> FeedMenu(vm, item) { menuId = null } }
    }

    Box(Modifier.fillMaxSize()) {
        TabPage {
            when {
                selecting -> PageHeader("选择视频") {
                    TextButton(onClick = vm::selectUndownloadedVisible) { Text("选中未下载") }
                }
                else -> Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = pageGutter, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourcePickerTitle(vm.discovery, Modifier.weight(1f))
                    ToolButton(Icons.Rounded.Search, "搜索当前列表或本机索引", action = onSearch)
                    ToolButton(Icons.Rounded.Tune, "筛选和排序", if (filtered) Accent else TextPrimary) { filtering = true }
                    ToolButton(Icons.Rounded.Checklist, "批量下载", enabled = videos.isNotEmpty()) { vm.toggleSelectMode() }
                }
            }
            if (!selecting && searching) {
                Row(Modifier.fillMaxWidth().padding(start = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索：$query · ${videos.size} 个", modifier = Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = Accent, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = ::closeSearch) { Text("清除") }
                }
            } else if (!selecting) {
                SectionTabs(FeedRange.entries.map { it.label }, range.ordinal) { index ->
                    val next = FeedRange.entries[index]
                    if (range == next) {
                        if (grid.firstVisibleItemIndex > 0 || grid.firstVisibleItemScrollOffset > 0) {
                            scope.launch { grid.animateScrollToItem(0) }
                        } else refresh()
                    } else vm.changeRange(next)
                }
            }
            if (filtered && !selecting) {
                LazyRow(contentPadding = PaddingValues(horizontal = pageGutter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filters.labels()) { (label, reset) -> FilterChipPill("$label  ×", true) { vm.applyFilters(reset) } }
                }
            }
            PullToRefreshBox(isRefreshing = vm.loading && vm.items.isNotEmpty(), onRefresh = ::refresh,
                modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    vm.loading && vm.items.isEmpty() -> GridLoading()
                    vm.loadError.isNotEmpty() && vm.items.isEmpty() -> EmptyPanel(Icons.Rounded.CloudOff,
                        "暂时无法加载", vm.loadError, "重新加载", ::refresh)
                    videos.isEmpty() -> EmptyPanel(Icons.Rounded.SearchOff, "没有找到视频",
                        if (filtered || query.isNotBlank()) "当前已加载的 ${vm.items.size} 条视频中没有匹配项" else "可在筛选中选择全部显示，或继续加载",
                        if (filtered || searching) "清空条件" else "刷新", {
                            if (filtered || searching) { closeSearch(); vm.applyFilters(FeedFilters()) } else refresh()
                        }) {
                        if (vm.hasNext) MoreResults(vm)
                    }
                    else -> LazyVerticalGrid(
                        columns = videoColumns(), state = grid, contentPadding = gridPadding,
                        verticalArrangement = gridGap, horizontalArrangement = gridGap,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(videos, key = { _, item -> item.id }, span = { index, _ ->
                            GridItemSpan(if (spotlight && index == 0) maxLineSpan else 1)
                        }) { index, item ->
                            val video = remember(item) { item.toVideoEntry() }
                            val liked = vm.likes.isLiked(video)
                            val play = { onNavigateToPlayer(videos, index) }
                            val like = { vm.likes.toggle(video) }
                            val select: (() -> Unit)? = { vm.toggleSelect(item.id) }
                            val more = { menuId = item.id }
                            if (index == 0 && spotlight) {
                                val status = vm.downloadBadge(item) ?: if (item.deletedBefore) "曾删除" else ""
                                Spotlight(video, range, liked, like, play, select, more, status)
                            } else {
                                val badge = vm.downloadBadge(item) ?: when {
                                    item.ignored -> "已忽略"
                                    item.authorRelation == AuthorRelation.BLOCK -> "已屏蔽"
                                    item.deletedBefore -> "曾删除"
                                    else -> ""
                                }
                                VideoCard(video, liked, like, play, subtitle = video.byline(), badge = badge,
                                    selecting = selecting, checked = item.id in vm.selectedIds, onSelect = select,
                                    onMore = more, progress = vm.playbackHistory.find(video)?.progress ?: 0f)
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) { MoreResults(vm) }
                    }
                }
                if (showTop && !selecting) SmallFloatingActionButton(
                    onClick = { scope.launch { grid.animateScrollToItem(0) } },
                    containerColor = SurfaceVariant, contentColor = TextPrimary, shape = CircleShape,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                ) { Icon(Icons.Rounded.KeyboardArrowUp, "回到顶部") }
            }
        }
        if (selecting) Box(Modifier.align(Alignment.BottomCenter)) {
            SelectionBar(vm.selectedIds.size, videos.isNotEmpty() && videos.all { it.id in vm.selectedIds }, "下载",
                vm::clearSelection, vm::toggleSelectAllVisible, onAction = vm::downloadSelected)
        }
    }
}

private fun VideoEntry.byline() = listOfNotNull(tweetAccount.takeIf { it.isNotBlank() }?.let { "@${it.trimStart('@')}" },
    FormatUtils.fmtRelativeTime(postedAt).takeIf { it.isNotEmpty() }).joinToString(" · ")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Spotlight(video: VideoEntry, range: FeedRange, liked: Boolean, onLike: () -> Unit,
                      play: () -> Unit, select: (() -> Unit)?, more: () -> Unit, status: String) {
    val width = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - pageGutter * 2
    Box(Modifier.fillMaxWidth().height((width / 1.73f).coerceIn(176.dp, 288.dp)).clip(RoundedCornerShape(20.dp))
        .combinedClickable(onClickLabel = "播放", onClick = play, onLongClick = select, onLongClickLabel = "多选")) {
        VideoPoster(video.poster, Modifier.matchParentSize())
        PosterPreview(video)
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(.25f), .32f to Color.Transparent, 1f to Color.Black.copy(.92f))))
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.background(Accent, RoundedCornerShape(8.dp)).padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, null, tint = OnAccent, modifier = Modifier.size(15.dp))
                Text(if (range.isDiscover) range.label else "${range.label}精选", color = OnAccent, style = MaterialTheme.typography.labelMedium)
            }
            if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.labelSmall, color = PureWhite,
                modifier = Modifier.padding(start = 8.dp).background(Color.Black.copy(.5f), CircleShape).padding(horizontal = 8.dp, vertical = 4.dp))
            Spacer(Modifier.weight(1f))
            LikeButton(liked, onLike)
            ToolButton(Icons.Rounded.MoreHoriz, "更多操作", PureWhite, action = more)
        }
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(video.title.ifBlank { "视频 ${video.id}" }, style = MaterialTheme.typography.titleLarge, color = PureWhite,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOf(video.byline(), video.pv?.let { "${FormatUtils.fmtCount(it)} 次播放" }.orEmpty(),
                    FormatUtils.fmtDuration(video.durationSec)).filter { it.isNotBlank() }.joinToString("  ·  ")
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodySmall, color = PureWhite.copy(.88f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
            }
            Box(Modifier.size(48.dp).background(Accent, CircleShape), Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, null, tint = OnAccent, modifier = Modifier.size(31.dp))
            }
        }
    }
}

@Composable
private fun MoreResults(vm: WaterfallViewModel) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), Alignment.Center) {
        when {
            vm.loadingMore -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            vm.hasNext -> TextButton(onClick = { vm.loadMore(isManualRetry = true) }) {
                Text(when {
                    vm.loadMoreError.isNotEmpty() -> "${vm.loadMoreError} · 继续加载"
                    vm.searchQuery.isNotBlank() -> "加载下一页并搜索"
                    else -> "加载更多"
                }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            else -> Text("已显示全部视频", color = TextTertiary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun FeedMenu(vm: WaterfallViewModel, item: MediaItem, idol: Boolean = false, dismiss: () -> Unit) {
    val context = LocalContext.current
    ActionSheet(item.title.ifBlank { item.id }, dismiss) {
        val download = vm.downloadState(item.id, item.urlCd)
        val entry = item.toVideoEntry()
        val onNas = com.tw.downloader.data.download.canDownloadOnNas(entry)
        ActionRow(download.stage.icon, if (onNas && download.stage == DownloadStage.NEW) "下载到手机" else download.stage.action) {
            vm.downloadToPhone(entry); dismiss()
        }
        if (onNas) ActionRow(Icons.Rounded.CloudDownload, "下载到 NAS") {
            if (vm.nasDownloads.address.isBlank()) vm.showNasDownloads() else vm.downloadOnNas(entry)
            dismiss()
        }
        if (!idol) ActionRow(Icons.Rounded.Checklist, "批量选择") { vm.toggleSelect(item.id); dismiss() }
        if (item.tweetAccount.isNotBlank()) {
            if (!idol) ActionRow(Icons.Rounded.PersonSearch, "只看 @${item.tweetAccount}") {
                vm.applyFilters(vm.filters.copy(author = item.tweetAccount.trimStart('@'))); dismiss()
            }
            val followed = item.authorRelation == AuthorRelation.FOLLOW
            ActionRow(Icons.Rounded.PersonAdd, if (followed) "取消关注" else "关注作者") {
                vm.setAuthorRelation(item.tweetAccount, if (followed) AuthorRelation.NONE else AuthorRelation.FOLLOW); dismiss()
            }
            if (idol) ActionRow(Icons.Rounded.Block, "屏蔽作者") {
                vm.setAuthorRelation(item.tweetAccount, AuthorRelation.BLOCK); dismiss()
            }
        }
        if (idol) ActionRow(Icons.Rounded.Flag, "举报或申请移除") {
            openExternalUrl(context, DiscoverySource.TWI_IDOL.terms); dismiss()
        }
        if (FormatUtils.safeHttpUrl(item.tweetUrl) != null) ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "打开原帖") {
            openExternalUrl(context, item.tweetUrl); dismiss()
        } else if (item.urlCd.isNotBlank()) ActionRow(Icons.Rounded.Link, if (item.id in vm.resolvingSourceIds) "正在查询来源…" else "查询来源") {
            vm.resolveSource(item)
        }
        if (FormatUtils.safeHttpUrl(item.authorUrl) != null) ActionRow(Icons.Rounded.AccountCircle, "作者主页") {
            openExternalUrl(context, item.authorUrl); dismiss()
        }
        if (!item.downloaded) ActionRow(Icons.Rounded.VisibilityOff, if (item.ignored) "恢复显示" else "不感兴趣", TextSecondary) {
            vm.toggleIgnore(item); dismiss()
        }
    }
}

private fun FeedFilters.labels() = buildList {
    if (category.isNotEmpty()) add(WATERFALL_CATEGORIES.first { it.slug == category }.label to copy(category = ""))
    if (sort != WaterfallSort.DEFAULT) add(sort.label to copy(sort = WaterfallSort.DEFAULT))
    if (minDuration > 0) add("≥ ${minDuration}秒" to copy(minDuration = 0))
    if (author.isNotEmpty()) add("@$author" to copy(author = ""))
    if (seenFilter != SeenFilter.WATCHED || seenPeriod != SeenPeriod.WEEK) {
        add(seenFilter.label to copy(seenFilter = SeenFilter.WATCHED, seenPeriod = SeenPeriod.WEEK))
    }
    if (onlyUndownloaded) add("未下载" to copy(onlyUndownloaded = false))
    if (onlyFollowed) add("已关注" to copy(onlyFollowed = false))
    if (showHidden) add("含隐藏" to copy(showHidden = false))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(initial: FeedFilters, range: FeedRange, onDismiss: () -> Unit, apply: (FeedFilters) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    ActionSheet("筛选和排序", onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            @Composable fun group(title: String, choices: @Composable FlowRowScope.() -> Unit) {
                Text(title, color = TextSecondary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), content = choices)
            }
            group(if (range.isDiscover) "分类 · 选择后切换到总榜" else "分类") {
                WATERFALL_CATEGORIES.forEach { item ->
                    FilterChipPill(item.label, item.slug == draft.category) { draft = draft.copy(category = item.slug) }
                }
            }
            group("排序") {
                WaterfallSort.entries.forEach { sort ->
                    FilterChipPill(sort.label, sort == draft.sort) { draft = draft.copy(sort = sort) }
                }
            }
            group("最短时长") {
                listOf(0, 10, 30, 60).forEach { seconds ->
                    FilterChipPill(if (seconds == 0) "不限" else "$seconds 秒", seconds == draft.minDuration) { draft = draft.copy(minDuration = seconds) }
                }
            }
            group("观看状态 · 实际播放满 2 秒计为看过，进度达 90% 计为看完") {
                SeenFilter.entries.forEach { filter ->
                    FilterChipPill(filter.label, draft.seenFilter == filter) { draft = draft.copy(seenFilter = filter) }
                }
            }
            if (draft.seenFilter != SeenFilter.ALL) group("去重周期") {
                SeenPeriod.entries.forEach { period ->
                    FilterChipPill(period.label, draft.seenPeriod == period) { draft = draft.copy(seenPeriod = period) }
                }
            }
            group("显示范围") {
                FilterChipPill("仅未下载", draft.onlyUndownloaded) { draft = draft.copy(onlyUndownloaded = !draft.onlyUndownloaded) }
                FilterChipPill("仅关注", draft.onlyFollowed) { draft = draft.copy(onlyFollowed = !draft.onlyFollowed) }
                FilterChipPill("包含隐藏", draft.showHidden) { draft = draft.copy(showHidden = !draft.showHidden) }
                if (draft.author.isNotBlank()) FilterChipPill("@${draft.author} ×", true) { draft = draft.copy(author = "") }
            }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { draft = FeedFilters() }, modifier = Modifier.weight(1f)) { Text("重置") }
                Button(onClick = { apply(draft) }, modifier = Modifier.weight(1.7f)) { Text("应用筛选") }
            }
        }
    }
}
