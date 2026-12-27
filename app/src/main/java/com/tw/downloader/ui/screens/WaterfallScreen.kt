package com.tw.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.tw.downloader.data.model.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaterfallScreen(
    vm: WaterfallViewModel,
    onNavigateToPlayer: (List<MediaItem>, Int) -> Unit,
) {
    val context = LocalContext.current
    val gridState = rememberLazyStaggeredGridState()
    val scope = rememberCoroutineScope()
    val pullState = rememberPullToRefreshState()

    var searchExpanded by remember { mutableStateOf(vm.searchQuery.isNotEmpty()) }
    var filtersExpanded by remember { mutableStateOf(false) }

    val visibleItems = vm.visibleItems
    val rankMap = remember(vm.items) {
        vm.items.withIndex().associate { (idx, item) -> item.id to (idx + 1) }
    }
    val undownloadedVisibleCount = remember(visibleItems) {
        visibleItems.count { !it.downloaded }
    }
    val allSelected = remember(visibleItems, vm.selectedIds) {
        visibleItems.isNotEmpty() && visibleItems.all { it.id in vm.selectedIds }
    }
    val showBackTop by remember {
        derivedStateOf { gridState.firstVisibleItemIndex >= 4 }
    }

    // Infinite scroll trigger when approaching the end of the grid
    val shouldLoadMore by remember {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val total = layout.totalItemsCount
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 4
        }
    }
    LaunchedEffect(shouldLoadMore, vm.loading, vm.loadingMore, vm.hasNext) {
        if (shouldLoadMore && !vm.loading && !vm.loadingMore && vm.hasNext && vm.loadMoreError.isEmpty()) {
            vm.loadMore(isManualRetry = false)
        }
    }

    // Reset scroll on range switch
    LaunchedEffect(vm.currentRange, vm.selectedCategory) {
        if (vm.items.isNotEmpty()) gridState.scrollToItem(0)
    }

    Box(modifier = Modifier.fillMaxSize().background(Background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ── Header Bar ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DouyinLogoMark(size = 24.dp)
                Spacer(Modifier.width(7.dp))
                Text(
                    "X下载器",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = PureWhite,
                )
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconCircleButton(
                        onClick = {
                            if (searchExpanded && vm.searchQuery.isNotEmpty()) {
                                vm.updateSearchQuery("")
                            }
                            searchExpanded = !searchExpanded
                        },
                        backgroundColor = if (searchExpanded || vm.searchQuery.isNotEmpty()) {
                            Accent.copy(alpha = 0.18f)
                        } else Fill,
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = "搜索",
                            tint = if (searchExpanded || vm.searchQuery.isNotEmpty()) Accent else TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = {
                            if (visibleItems.isNotEmpty()) onNavigateToPlayer(visibleItems, 0)
                        },
                        enabled = visibleItems.isNotEmpty(),
                    ) {
                        Icon(
                            Icons.Outlined.PlayCircleOutline,
                            contentDescription = "沉浸刷片",
                            tint = if (visibleItems.isNotEmpty()) TextPrimary else TextTertiary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = { vm.toggleSelectMode() },
                        backgroundColor = if (vm.selectMode) Accent.copy(alpha = 0.18f) else Fill,
                    ) {
                        Icon(
                            if (vm.selectMode) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                            contentDescription = "多选",
                            tint = if (vm.selectMode) Accent else TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = {
                            scope.launch { gridState.animateScrollToItem(0) }
                            vm.loadData()
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Refresh,
                            contentDescription = if (vm.currentRange == FeedRange.RANDOM) "换一批" else "刷新",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // ── Expandable Search Bar ──
            AnimatedVisibility(visible = searchExpanded) {
                DouyinSearchBar(
                    query = vm.searchQuery,
                    placeholder = "搜索已加载视频标题、ID 或 @作者",
                    onQueryChange = { vm.updateSearchQuery(it) },
                    onClear = { vm.updateSearchQuery("") },
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }

            // ── Primary Channel Tabs (Rankings | Discover) ──
            ChannelTabsStrip(
                currentRange = vm.currentRange,
                onSelect = { vm.changeRange(it) },
            )

            // ── Compact Secondary Filter Strip ──
            FilterStripHeader(
                activeFilterCount = vm.activeFilterCount,
                expanded = filtersExpanded,
                onToggleExpanded = { filtersExpanded = !filtersExpanded },
                loading = vm.loading,
                visibleCount = visibleItems.size,
                totalCount = vm.items.size,
                downloadedCount = vm.downloadedTotalCount,
                onlyUndownloaded = vm.onlyUndownloaded,
                onToggleUndownloaded = { vm.toggleOnlyUndownloaded() },
                onlyFollowed = vm.onlyFollowed,
                onToggleFollowed = { vm.toggleOnlyFollowed() },
                hiddenCount = vm.hiddenCount,
                showHidden = vm.showHidden,
                onToggleShowHidden = { vm.toggleShowHidden() },
                authorFilter = vm.authorFilter,
                onClearAuthor = { vm.filterByAuthor(vm.authorFilter) },
            )

            // ── Expandable Filter Panel (Category / Sort / Min Duration) ──
            AnimatedVisibility(
                visible = filtersExpanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                ExpandedFiltersPanel(
                    selectedCategory = vm.selectedCategory,
                    onCategoryChange = { vm.changeCategory(it) },
                    sortMode = vm.sortMode,
                    onSortChange = { vm.changeSort(it) },
                    minDuration = vm.minDuration,
                    onMinDurationChange = { vm.changeMinDuration(it) },
                    onClearAll = { vm.clearFilters() },
                )
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(Border)
            )

            // ── Content Area with Pull-to-Refresh ──
            PullToRefreshBox(
                isRefreshing = vm.loading && vm.items.isNotEmpty(),
                onRefresh = { vm.loadData() },
                state = pullState,
                modifier = Modifier.weight(1f),
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = vm.loading && vm.items.isNotEmpty(),
                        modifier = Modifier.align(Alignment.TopCenter),
                        containerColor = Surface,
                        color = Accent,
                    )
                },
            ) {
                when {
                    vm.loading && vm.items.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = Accent,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(26.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text("加载中...", fontSize = 13.sp, color = TextSecondary)
                            }
                        }
                    }

                    vm.loadError.isNotEmpty() && vm.items.isEmpty() -> {
                        Box(
                            Modifier.fillMaxSize().padding(28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    vm.loadError,
                                    color = Accent,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                )
                                Spacer(Modifier.height(14.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Fill)
                                        .clickable { vm.loadData() }
                                        .padding(horizontal = 18.dp, vertical = 8.dp),
                                ) {
                                    Text("重试", fontSize = 13.sp, color = PureWhite, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }

                    visibleItems.isEmpty() -> {
                        Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Outlined.LocalFireDepartment,
                                    contentDescription = null,
                                    tint = TextTertiary,
                                    modifier = Modifier.size(40.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "暂无符合条件的视频",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextPrimary,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (vm.activeFilterCount > 0 || vm.searchQuery.isNotEmpty())
                                        "可尝试放宽筛选条件，或下拉刷新"
                                    else "下拉刷新重试",
                                    fontSize = 12.5.sp,
                                    color = TextTertiary,
                                )
                                if (vm.activeFilterCount > 0 || vm.searchQuery.isNotEmpty()) {
                                    Spacer(Modifier.height(12.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Fill)
                                            .clickable { vm.clearFilters() }
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                    ) {
                                        Text("清空筛选", fontSize = 12.5.sp, color = PureWhite)
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        LazyVerticalStaggeredGrid(
                            columns = StaggeredGridCells.Fixed(2),
                            state = gridState,
                            contentPadding = PaddingValues(
                                start = 10.dp,
                                end = 10.dp,
                                top = 10.dp,
                                bottom = if (vm.selectMode || vm.selectedIds.isNotEmpty()) 96.dp else 20.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalItemSpacing = 14.dp,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(visibleItems, key = { _, item -> item.id }) { index, item ->
                                val thumbSrc = vm.thumbnailOverrides[item.id] ?: item.thumbnail
                                MediaCard(
                                    item = item,
                                    thumbSrc = thumbSrc,
                                    rank = rankMap[item.id] ?: (index + 1),
                                    selectMode = vm.selectMode,
                                    isSelected = item.id in vm.selectedIds,
                                    isResolvingSource = item.id in vm.resolvingSourceIds,
                                    onClick = {
                                        if (vm.selectMode) {
                                            vm.toggleSelect(item.id)
                                        } else {
                                            onNavigateToPlayer(visibleItems, index)
                                        }
                                    },
                                    onLongClick = { vm.toggleSelect(item.id) },
                                    onToggleSelect = { vm.toggleSelect(item.id) },
                                    onToggleIgnore = { vm.toggleIgnore(item) },
                                    onOpenAuthor = { openExternalUrl(context, item.authorUrl) },
                                    onFilterAuthor = { vm.filterByAuthor(item.tweetAccount) },
                                    onOpenTweet = { openExternalUrl(context, item.tweetUrl) },
                                    onResolveSource = { vm.resolveSource(item) },
                                )
                            }

                            item(span = StaggeredGridItemSpan.FullLine) {
                                FeedFooter(
                                    loadingMore = vm.loadingMore,
                                    loadMoreError = vm.loadMoreError,
                                    hasNext = vm.hasNext,
                                    isSearching = vm.searchQuery.isNotBlank(),
                                    onLoadMore = { vm.loadMore(isManualRetry = true) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // ── Back to Top button ──
        if (showBackTop && !vm.selectMode && vm.selectedIds.isEmpty()) {
            IconCircleButton(
                onClick = { scope.launch { gridState.animateScrollToItem(0) } },
                size = 38.dp,
                backgroundColor = Surface,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp)
                    .border(0.75.dp, BorderStrong, CircleShape),
            ) {
                Icon(
                    Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "回到顶部",
                    tint = TextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // ── Floating Selection Action Dock ──
        AnimatedVisibility(
            visible = vm.selectMode || vm.selectedIds.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            val canDownload = vm.downloading || vm.selectedIds.isNotEmpty()
            FloatingSelectionDock(
                selectedCount = vm.selectedIds.size,
                allSelected = allSelected,
                primaryLabel = if (vm.downloading) "停止" else "立即下载",
                primaryEnabled = canDownload,
                onCancel = { vm.clearSelection() },
                onToggleAll = { vm.toggleSelectAllVisible() },
                onPrimary = { vm.downloadSelected() },
                extraActionLabel = if (undownloadedVisibleCount in 1 until visibleItems.size) {
                    "选未下($undownloadedVisibleCount)"
                } else null,
                onExtraAction = { vm.selectUndownloadedVisible() },
            )
        }
    }
}

@Composable
private fun ChannelTabsStrip(
    currentRange: FeedRange,
    onSelect: (FeedRange) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FeedRange.rankingTabs.forEach { range ->
            ChannelTabItem(
                label = range.label,
                selected = range == currentRange,
                onClick = { onSelect(range) },
            )
        }
        Box(
            Modifier
                .padding(horizontal = 4.dp)
                .width(1.dp)
                .height(14.dp)
                .background(BorderStrong)
        )
        FeedRange.discoverTabs.forEach { range ->
            ChannelTabItem(
                label = range.label,
                selected = range == currentRange,
                onClick = { onSelect(range) },
            )
        }
    }
}

@Composable
private fun ChannelTabItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) PureWhite else TextSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun FilterStripHeader(
    activeFilterCount: Int,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    loading: Boolean,
    visibleCount: Int,
    totalCount: Int,
    downloadedCount: Int,
    onlyUndownloaded: Boolean,
    onToggleUndownloaded: () -> Unit,
    onlyFollowed: Boolean,
    onToggleFollowed: () -> Unit,
    hiddenCount: Int,
    showHidden: Boolean,
    onToggleShowHidden: () -> Unit,
    authorFilter: String,
    onClearAuthor: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChipPill(
            label = if (activeFilterCount > 0) "筛选($activeFilterCount)" else "筛选",
            active = expanded || activeFilterCount > 0,
            onClick = onToggleExpanded,
            leadingContent = {
                Icon(
                    Icons.Outlined.Tune,
                    contentDescription = null,
                    tint = if (expanded || activeFilterCount > 0) PureWhite else TextSecondary,
                    modifier = Modifier.size(13.dp),
                )
            },
        )
        FilterChipPill(
            label = "未下载",
            active = onlyUndownloaded,
            onClick = onToggleUndownloaded,
        )
        FilterChipPill(
            label = "仅看关注",
            active = onlyFollowed,
            onClick = onToggleFollowed,
        )
        if (hiddenCount > 0) {
            FilterChipPill(
                label = "已隐藏 $hiddenCount",
                active = showHidden,
                onClick = onToggleShowHidden,
            )
        }
        if (authorFilter.isNotEmpty()) {
            FilterChipPill(
                label = "@$authorFilter ×",
                active = true,
                onClick = onClearAuthor,
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(
            text = if (loading) "加载中…" else "$visibleCount/$totalCount · 入库 $downloadedCount",
            fontSize = 11.5.sp,
            color = TextTertiary,
            maxLines = 1,
        )
    }
}

@Composable
private fun ExpandedFiltersPanel(
    selectedCategory: String,
    onCategoryChange: (String) -> Unit,
    sortMode: WaterfallSort,
    onSortChange: (WaterfallSort) -> Unit,
    minDuration: Int,
    onMinDurationChange: (Int) -> Unit,
    onClearAll: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(BackgroundElevated)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Categories
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("分类", fontSize = 11.5.sp, color = TextTertiary, modifier = Modifier.width(30.dp))
            WATERFALL_CATEGORIES.forEach { cat ->
                FilterChipPill(
                    label = cat.label,
                    active = selectedCategory == cat.slug,
                    onClick = { onCategoryChange(cat.slug) },
                )
            }
        }
        // Sort
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("排序", fontSize = 11.5.sp, color = TextTertiary, modifier = Modifier.width(30.dp))
            WaterfallSort.entries.forEach { s ->
                FilterChipPill(
                    label = s.label,
                    active = sortMode == s,
                    onClick = { onSortChange(s) },
                )
            }
        }
        // Min duration + Clear
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("时长", fontSize = 11.5.sp, color = TextTertiary, modifier = Modifier.width(30.dp))
            listOf(0 to "全部", 10 to "≥10秒", 30 to "≥30秒", 60 to "≥60秒").forEach { (sec, label) ->
                FilterChipPill(
                    label = label,
                    active = minDuration == sec,
                    onClick = { onMinDurationChange(sec) },
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                "重置",
                fontSize = 12.sp,
                color = Accent,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable(onClick = onClearAll)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaCard(
    item: MediaItem,
    thumbSrc: String,
    rank: Int,
    selectMode: Boolean,
    isSelected: Boolean,
    isResolvingSource: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onToggleIgnore: () -> Unit,
    onOpenAuthor: () -> Unit,
    onFilterAuthor: () -> Unit,
    onOpenTweet: () -> Unit,
    onResolveSource: () -> Unit,
) {
    val isDim = item.ignored || item.authorRelation == AuthorRelation.BLOCK
    val borderColor by animateColorAsState(
        if (isSelected) Accent else Color.Transparent,
        label = "cardBorder",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isDim) 0.52f else 1f)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        // Cover container
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 128.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Surface)
                .border(
                    width = if (isSelected) 2.dp else 0.dp,
                    color = borderColor,
                    shape = RoundedCornerShape(10.dp),
                ),
        ) {
            if (thumbSrc.isNotEmpty()) {
                AsyncImage(
                    model = thumbSrc,
                    contentDescription = item.title,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Box(
                    Modifier.fillMaxWidth().height(160.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = PureWhite.copy(alpha = 0.2f),
                        modifier = Modifier.size(36.dp),
                    )
                }
            }

            // Bottom gradient scrim
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(64.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        )
                    )
            )

            // Top-left: selection circle + quick ignore button
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) Accent else Color.Black.copy(alpha = 0.45f))
                        .border(
                            1.5.dp,
                            if (isSelected) Accent else PureWhite.copy(alpha = 0.85f),
                            CircleShape,
                        )
                        .clickable(onClick = onToggleSelect),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "已选",
                            tint = PureWhite,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                if (!selectMode) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable(onClick = onToggleIgnore),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (item.ignored) Icons.Rounded.Refresh else Icons.Outlined.Close,
                            contentDescription = if (item.ignored) "恢复" else "忽略",
                            tint = PureWhite.copy(alpha = 0.88f),
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }

            // Top-right: follow / downloaded / deleted / rank badges
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.authorRelation == AuthorRelation.FOLLOW) {
                    StatusPillBadge("关注", Accent.copy(alpha = 0.9f))
                }
                when {
                    item.downloaded -> StatusPillBadge("已下", Success.copy(alpha = 0.9f))
                    item.deletedBefore -> StatusPillBadge("曾删", Amber.copy(alpha = 0.9f), Background)
                }
                RankBadge(rank)
            }

            // Bottom metrics row
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.favorite != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                Icons.Outlined.FavoriteBorder,
                                contentDescription = null,
                                tint = PureWhite.copy(alpha = 0.92f),
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                FormatUtils.fmtCount(item.favorite),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = PureWhite.copy(alpha = 0.94f),
                            )
                        }
                    }
                    if (item.pv != null && item.pv > 0L) {
                        Text(
                            FormatUtils.fmtCount(item.pv),
                            fontSize = 11.sp,
                            color = PureWhite.copy(alpha = 0.8f),
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val durText = FormatUtils.fmtDuration(item.duration)
                    if (durText.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.56f))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(durText, fontSize = 10.sp, color = PureWhite.copy(alpha = 0.92f))
                        }
                    } else if (item.fileSize > 0L) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.56f))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                FormatUtils.fmtFileSize(item.fileSize),
                                fontSize = 9.5.sp,
                                color = PureWhite.copy(alpha = 0.9f),
                            )
                        }
                    }
                }
            }
        }

        // Info below cover
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title.ifEmpty { item.id },
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val displayAuthor = item.tweetAccount.ifEmpty { item.id.take(10) }
                    Text(
                        text = "@$displayAuthor",
                        fontSize = 11.sp,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clickable(enabled = item.authorUrl.isNotEmpty()) { onOpenAuthor() },
                    )
                    if (item.tweetAccount.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(3.dp))
                                .background(Fill)
                                .clickable(onClick = onFilterAuthor)
                                .padding(horizontal = 3.5.dp, vertical = 0.5.dp),
                        ) {
                            Text("筛", fontSize = 9.5.sp, color = TextSecondary)
                        }
                    }
                    val rel = FormatUtils.fmtRelativeTime(item.postedAt)
                    if (rel.isNotEmpty()) {
                        Text("· $rel", fontSize = 10.sp, color = TextTertiary, maxLines = 1)
                    }
                }

                Spacer(Modifier.width(4.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (item.commentCount != null && item.commentCount > 0L) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                Icons.Outlined.ChatBubbleOutline,
                                contentDescription = null,
                                tint = TextTertiary,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                FormatUtils.fmtCount(item.commentCount),
                                fontSize = 10.sp,
                                color = TextTertiary,
                            )
                        }
                    }
                    when {
                        FormatUtils.safeHttpUrl(item.tweetUrl) != null -> {
                            Row(
                                modifier = Modifier.clickable(onClick = onOpenTweet),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.OpenInNew,
                                    contentDescription = "原帖",
                                    tint = TextSecondary,
                                    modifier = Modifier.size(11.dp),
                                )
                                Text("原帖", fontSize = 10.5.sp, color = TextSecondary)
                            }
                        }
                        item.urlCd.isNotEmpty() -> {
                            if (isResolvingSource) {
                                CircularProgressIndicator(
                                    color = Accent,
                                    strokeWidth = 1.5.dp,
                                    modifier = Modifier.size(11.dp),
                                )
                            } else {
                                Text(
                                    "来源",
                                    fontSize = 10.5.sp,
                                    color = TextSecondary,
                                    modifier = Modifier.clickable(onClick = onResolveSource),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedFooter(
    loadingMore: Boolean,
    loadMoreError: String,
    hasNext: Boolean,
    isSearching: Boolean,
    onLoadMore: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loadingMore -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        color = Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Text("正在加载更多…", fontSize = 12.sp, color = TextSecondary)
                }
            }
            loadMoreError.isNotEmpty() -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(loadMoreError, fontSize = 12.sp, color = Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Fill)
                            .clickable(onClick = onLoadMore)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("重试", fontSize = 12.sp, color = PureWhite)
                    }
                }
            }
            hasNext -> {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Fill)
                        .clickable(onClick = onLoadMore)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        if (isSearching) "继续加载更多视频" else "加载更多",
                        fontSize = 12.sp,
                        color = TextPrimary,
                    )
                }
            }
            else -> {
                Text("已经到底了，没有更多视频了", fontSize = 12.sp, color = TextTertiary)
            }
        }
    }
}
