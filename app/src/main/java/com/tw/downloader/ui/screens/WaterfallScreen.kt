package com.tw.downloader.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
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

    // Spin refresh icon while loading
    val infiniteTransition = rememberInfiniteTransition(label = "refreshSpin")
    val refreshAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "refreshAngle",
    )

    // Infinite scroll trigger when approaching the end of the grid
    val shouldLoadMore by remember {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val total = layout.totalItemsCount
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 4
        }
    }
    LaunchedEffect(shouldLoadMore, vm.loading, vm.hasNext, visibleItems.size, vm.searchQuery) {
        if (visibleItems.isNotEmpty() && shouldLoadMore && !vm.loading && !vm.loadingMore && vm.hasNext && vm.loadMoreError.isEmpty()) {
            vm.loadMore(isManualRetry = false)
        }
    }

    // Reset scroll on range/category switch
    val scrollKey = "${vm.currentRange}:${vm.selectedCategory}:${vm.sortMode}"
    var lastScrollKey by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(scrollKey) }
    LaunchedEffect(scrollKey) {
        if (scrollKey != lastScrollKey) gridState.scrollToItem(0)
        lastScrollKey = scrollKey
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Background),
    ) {
        // Subtle neon ambient top glow
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .background(DouyinGradients.subtleAmbient),
        )

        Column(modifier = Modifier.fillMaxSize()) {
            // ── Ultra-clean Header Bar ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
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
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconCircleButton(
                        onClick = {
                            if (searchExpanded && vm.searchQuery.isNotEmpty()) {
                                vm.updateSearchQuery("")
                            }
                            searchExpanded = !searchExpanded
                        },
                        size = 36.dp,
                        backgroundColor = if (searchExpanded || vm.searchQuery.isNotEmpty()) {
                            Accent.copy(alpha = 0.2f)
                        } else Color.Transparent,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_search),
                            contentDescription = "搜索",
                            tint = if (searchExpanded || vm.searchQuery.isNotEmpty()) Accent else PureWhite.copy(alpha = 0.88f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = {
                            if (visibleItems.isNotEmpty()) onNavigateToPlayer(visibleItems, 0)
                        },
                        size = 36.dp,
                        backgroundColor = Color.Transparent,
                        enabled = visibleItems.isNotEmpty(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_play_circle),
                            contentDescription = "沉浸刷片",
                            tint = if (visibleItems.isNotEmpty()) PureWhite.copy(alpha = 0.88f) else TextTertiary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = { vm.toggleSelectMode() },
                        size = 36.dp,
                        backgroundColor = if (vm.selectMode) Accent.copy(alpha = 0.2f) else Color.Transparent,
                    ) {
                        Icon(
                            painter = painterResource(if (vm.selectMode) R.drawable.ic_dy_checkbox_on else R.drawable.ic_dy_checkbox_off),
                            contentDescription = "多选",
                            tint = if (vm.selectMode) Accent else PureWhite.copy(alpha = 0.88f),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = {
                            scope.launch { gridState.animateScrollToItem(0) }
                            vm.loadData()
                        },
                        size = 36.dp,
                        backgroundColor = Color.Transparent,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_refresh),
                            contentDescription = if (vm.currentRange == FeedRange.RANDOM) "换一批" else "刷新",
                            tint = PureWhite.copy(alpha = 0.88f),
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer {
                                    rotationZ = if (vm.loading) refreshAngle else 0f
                                },
                        )
                    }
                }
            }

            // ── Expandable Search Bar ──
            AnimatedVisibility(
                visible = searchExpanded,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                DouyinSearchBar(
                    query = vm.searchQuery,
                    placeholder = "搜索视频标题、ID 或 @作者",
                    onQueryChange = { vm.updateSearchQuery(it) },
                    onClear = { vm.updateSearchQuery("") },
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                )
            }

            // ── Signature Douyin Bold Underline Channel Tabs ──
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

            // ── Expandable Filter Panel ──
            AnimatedVisibility(
                visible = filtersExpanded,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(200)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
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
                        containerColor = SurfaceVariant,
                        color = Accent,
                    )
                },
            ) {
                when {
                    vm.loading && vm.items.isEmpty() -> {
                        DouyinSkeletonGrid()
                    }

                    vm.loadError.isNotEmpty() && vm.items.isEmpty() -> {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    vm.loadError,
                                    color = AccentSoft,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                )
                                Spacer(Modifier.height(16.dp))
                                DouyinGradientButton(
                                    text = "重新加载",
                                    onClick = { vm.loadData() },
                                    height = 38.dp,
                                )
                            }
                        }
                    }

                    visibleItems.isEmpty() -> {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_dy_fire),
                                    contentDescription = null,
                                    tint = TextTertiary,
                                    modifier = Modifier.size(44.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "暂无符合条件的视频",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (vm.activeFilterCount > 0 || vm.searchQuery.isNotEmpty())
                                        "放宽筛选条件，或下拉换一批"
                                    else "下拉刷新重试",
                                    fontSize = 12.5.sp,
                                    color = TextTertiary,
                                )
                                if (vm.hasNext && !vm.loading) {
                                    FeedFooter(
                                        loadingMore = vm.loadingMore,
                                        loadMoreError = vm.loadMoreError,
                                        hasNext = true,
                                        isSearching = vm.searchQuery.isNotBlank(),
                                        onLoadMore = { vm.loadMore(isManualRetry = true) },
                                    )
                                }
                                if (vm.activeFilterCount > 0 || vm.searchQuery.isNotEmpty()) {
                                    Spacer(Modifier.height(14.dp))
                                    DouyinGradientButton(
                                        text = "清空筛选",
                                        onClick = { vm.clearFilters() },
                                        height = 36.dp,
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        LazyVerticalStaggeredGrid(
                            columns = StaggeredGridCells.Fixed(2),
                            state = gridState,
                            contentPadding = PaddingValues(
                                start = 8.dp,
                                end = 8.dp,
                                top = 6.dp,
                                bottom = if (vm.selectMode || vm.selectedIds.isNotEmpty()) 112.dp else 94.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalItemSpacing = 12.dp,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(visibleItems, key = { _, item -> item.id }) { index, item ->
                                val video = remember(item) { item.toVideoEntry() }
                                MediaCard(
                                    item = item,
                                    thumbSrc = item.thumbnail,
                                    rank = rankMap[item.id] ?: (index + 1),
                                    selectMode = vm.selectMode,
                                    isSelected = item.id in vm.selectedIds,
                                    isLiked = vm.likes.isLiked(video),
                                    onToggleLike = { vm.likes.toggle(video) },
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

        // ── Animated Back to Top floating button (above translucent bottom bar) ──
        AnimatedVisibility(
            visible = showBackTop && !vm.selectMode && vm.selectedIds.isEmpty(),
            enter = fadeIn(tween(200)) + scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy)) +
                slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut(tween(160)) + scaleOut(tween(160)) +
                slideOutVertically(targetOffsetY = { it / 2 }),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = 78.dp),
        ) {
            IconCircleButton(
                onClick = { scope.launch { gridState.animateScrollToItem(0) } },
                size = 40.dp,
                backgroundColor = Color(0xE01A1A26),
                modifier = Modifier.border(0.9.dp, DouyinGradients.neon, CircleShape),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_dy_up),
                    contentDescription = "回到顶部",
                    tint = PureWhite,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        // ── Animated Floating Selection Action Dock ──
        AnimatedVisibility(
            visible = vm.selectMode || vm.selectedIds.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
            ) + fadeIn(tween(200)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(180, easing = DouyinEaseOut),
            ) + fadeOut(tween(160)),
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
                    "未下($undownloadedVisibleCount)"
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
            .padding(horizontal = 14.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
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
                .width(1.dp)
                .height(12.dp)
                .background(BorderStrong),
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
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.08f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "channelScale",
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) PureWhite else TextSecondary,
        animationSpec = tween(200, easing = DouyinEaseOut),
        label = "channelColor",
    )
    val indicatorWidth by animateDpAsState(
        targetValue = if (selected) 20.dp else 0.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMedium),
        label = "channelBarW",
    )

    Column(
        modifier = Modifier
            .bounceClickable(pressedScale = 0.9f, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            modifier = Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .width(indicatorWidth)
                .height(2.8.dp)
                .clip(RoundedCornerShape(50))
                .background(DouyinGradients.neonHorizontal),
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
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChipPill(
            label = if (activeFilterCount > 0) "筛选 $activeFilterCount" else "筛选",
            active = expanded || activeFilterCount > 0,
            onClick = onToggleExpanded,
            leadingContent = {
                Icon(
                    painter = painterResource(R.drawable.ic_dy_tune),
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
        Spacer(Modifier.width(2.dp))
        Text(
            text = if (loading) "同步中…" else "$visibleCount/$totalCount · 入库 $downloadedCount",
            fontSize = 11.sp,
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
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(BackgroundElevated)
            .border(0.5.dp, Border, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .bounceClickable(onClick = onClearAll)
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
    isLiked: Boolean,
    onToggleLike: () -> Unit,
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
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val isDim = item.ignored || item.authorRelation == AuthorRelation.BLOCK
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) Accent else Color.Transparent,
        animationSpec = tween(180),
        label = "cardBorder",
    )
    val dimAlpha by animateFloatAsState(
        targetValue = if (isDim) 0.48f else 1f,
        animationSpec = tween(220),
        label = "cardDimAlpha",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interactionSource, targetScale = 0.96f)
            .alpha(dimAlpha)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        // Cover container
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 136.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Surface)
                .border(
                    width = if (isSelected) 2.dp else 0.5.dp,
                    color = if (isSelected) borderColor else Color.White.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                ),
        ) {
            if (thumbSrc.isNotEmpty()) {
                val model = remember(thumbSrc) {
                    ImageRequest.Builder(context)
                        .data(thumbSrc)
                        .crossfade(280)
                        .build()
                }
                AsyncImage(
                    model = model,
                    contentDescription = item.title,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(172.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_dy_play),
                        contentDescription = null,
                        tint = PureWhite.copy(alpha = 0.22f),
                        modifier = Modifier.size(34.dp),
                    )
                }
            }

            // Smooth multi-stop bottom gradient scrim
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(74.dp)
                    .background(DouyinGradients.cardBottomScrim),
            )

            // Top-left: minimal selection circle & quick ignore
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(21.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) DouyinGradients.brand
                            else androidx.compose.ui.graphics.Brush.linearGradient(
                                listOf(Color.Black.copy(alpha = 0.36f), Color.Black.copy(alpha = 0.36f)),
                            ),
                        )
                        .border(
                            1.3.dp,
                            if (isSelected) Accent else PureWhite.copy(alpha = 0.72f),
                            CircleShape,
                        )
                        .bounceClickable(pressedScale = 0.85f, onClick = onToggleSelect),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_check_bold),
                            contentDescription = "已选",
                            tint = PureWhite,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                if (!selectMode) {
                    Box(
                        modifier = Modifier
                            .size(21.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.34f))
                            .bounceClickable(pressedScale = 0.85f, onClick = onToggleIgnore),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(if (item.ignored) R.drawable.ic_dy_refresh else R.drawable.ic_dy_close),
                            contentDescription = if (item.ignored) "恢复" else "忽略",
                            tint = PureWhite.copy(alpha = 0.85f),
                            modifier = Modifier.size(11.dp),
                        )
                    }
                }
            }

            // Top-right: concise badges + gradient rank
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.authorRelation == AuthorRelation.FOLLOW) {
                    StatusPillBadge("关注", Accent.copy(alpha = 0.92f))
                }
                when {
                    item.downloaded -> StatusPillBadge("已下", Success.copy(alpha = 0.9f), Background)
                    item.deletedBefore -> StatusPillBadge("曾删", Amber.copy(alpha = 0.92f), Background)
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
                    Row(
                        modifier = if (selectMode) Modifier else Modifier.bounceClickable(onClick = onToggleLike),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(
                            painter = painterResource(if (isLiked) R.drawable.ic_dy_heart_filled else R.drawable.ic_dy_heart_outline),
                            contentDescription = if (isLiked) "取消点赞" else "点赞",
                            tint = if (isLiked) Accent else PureWhite,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            FormatUtils.likeLabel(item.favorite, isLiked),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PureWhite,
                        )
                    }
                    if (item.pv != null && item.pv > 0L) {
                        Text(
                            FormatUtils.fmtCount(item.pv),
                            fontSize = 10.5.sp,
                            color = PureWhite.copy(alpha = 0.78f),
                        )
                    }
                }
                val durText = FormatUtils.fmtDuration(item.duration)
                val rightTag = durText.ifEmpty {
                    if (item.fileSize > 0L) FormatUtils.fmtFileSize(item.fileSize) else ""
                }
                if (rightTag.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.52f))
                            .padding(horizontal = 6.dp, vertical = 1.5.dp),
                    ) {
                        Text(rightTag, fontSize = 9.5.sp, fontWeight = FontWeight.Medium, color = PureWhite.copy(alpha = 0.94f))
                    }
                }
            }
        }

        // Clean Douyin-style minimal meta below cover
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 3.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = item.title.ifEmpty { item.id },
                fontSize = 12.8.sp,
                lineHeight = 16.5.sp,
                fontWeight = FontWeight.Medium,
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
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    val displayAuthor = item.tweetAccount.ifEmpty { item.id.take(10) }
                    DouyinInitialAvatar(
                        name = displayAuthor,
                        size = 16.dp,
                        showRing = item.authorRelation == AuthorRelation.FOLLOW,
                    )
                    Text(
                        text = displayAuthor,
                        fontSize = 11.sp,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clickable(enabled = item.authorUrl.isNotEmpty()) { onOpenAuthor() },
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.tweetAccount.isNotEmpty()) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_filter),
                            contentDescription = "仅看作者",
                            tint = TextTertiary,
                            modifier = Modifier
                                .size(13.dp)
                                .bounceClickable(onClick = onFilterAuthor),
                        )
                    }
                    when {
                        FormatUtils.safeHttpUrl(item.tweetUrl) != null -> {
                            Icon(
                                painter = painterResource(R.drawable.ic_dy_share_out),
                                contentDescription = "原帖",
                                tint = TextSecondary.copy(alpha = 0.85f),
                                modifier = Modifier
                                    .size(12.5.dp)
                                    .bounceClickable(onClick = onOpenTweet),
                            )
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
                                    "源",
                                    fontSize = 10.5.sp,
                                    color = AccentCyan,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.bounceClickable(onClick = onResolveSource),
                                )
                            }
                        }
                        item.commentCount != null && item.commentCount > 0L -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_dy_comment_outline),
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
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loadingMore -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DouyinLoadingDots(dotSize = 7.dp, spread = 8.dp)
                    Text("加载更多精彩…", fontSize = 12.sp, color = TextSecondary)
                }
            }
            loadMoreError.isNotEmpty() -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        loadMoreError,
                        fontSize = 12.sp,
                        color = AccentSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Fill)
                            .bounceClickable(onClick = onLoadMore)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text("重试", fontSize = 11.5.sp, color = PureWhite, fontWeight = FontWeight.Medium)
                    }
                }
            }
            hasNext -> {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.08f))
                        .bounceClickable(onClick = onLoadMore)
                        .padding(horizontal = 18.dp, vertical = 7.dp),
                ) {
                    Text(
                        if (isSearching) "继续加载更多视频" else "加载更多",
                        fontSize = 12.sp,
                        color = TextPrimary,
                    )
                }
            }
            else -> {
                Text("— 已经刷到底了 —", fontSize = 11.5.sp, color = TextTertiary)
            }
        }
    }
}
