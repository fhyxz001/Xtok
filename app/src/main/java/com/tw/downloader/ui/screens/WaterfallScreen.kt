package com.tw.downloader.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun WaterfallScreen(
    vm: WaterfallViewModel,
    onNavigateToPlayer: (List<MediaItem>, Int) -> Unit,
) {
    var searchOpen by remember { mutableStateOf(false) }
    var showFilterSheet by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val visibleItems = vm.visibleItems

    // Infinite scroll: load next page when close to bottom
    LaunchedEffect(gridState, vm.visibleItems.size, vm.loadingMore, vm.loadMoreError) {
        snapshotFlow {
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to gridState.layoutInfo.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (last, total) ->
                if (total > 0 && last >= total - 6 && !vm.loading && !vm.loadingMore &&
                    vm.hasNext && vm.loadMoreError.isEmpty()
                ) {
                    vm.loadMore()
                }
            }
    }

    Box(modifier = Modifier.fillMaxSize().background(Background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: title + 3 actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("发现", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = PureWhite)
                Spacer(Modifier.weight(1f))
                IconCircleButton(
                    onClick = {
                        searchOpen = !searchOpen
                        if (!searchOpen && vm.searchQuery.isNotEmpty()) vm.updateSearchQuery("")
                    },
                    size = 34.dp,
                ) {
                    Icon(
                        if (searchOpen) Icons.Outlined.Close else Icons.Outlined.Search,
                        "搜索", tint = TextPrimary, modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconCircleButton(
                    onClick = { vm.toggleSelectMode() },
                    size = 34.dp,
                    backgroundColor = if (vm.selectMode) Accent.copy(alpha = 0.2f) else Fill,
                ) {
                    Icon(
                        Icons.Outlined.Checklist,
                        "多选", tint = if (vm.selectMode) Accent else TextPrimary, modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconCircleButton(
                    onClick = { vm.loadData() },
                    size = 34.dp,
                    enabled = !vm.loading,
                ) {
                    Icon(Icons.Outlined.Refresh, "刷新", tint = TextPrimary, modifier = Modifier.size(18.dp))
                }
            }

            if (searchOpen) {
                DouyinSearchBar(
                    query = vm.searchQuery,
                    placeholder = "搜索标题 / 作者",
                    onQueryChange = { vm.updateSearchQuery(it) },
                    onClear = { vm.updateSearchQuery("") },
                    modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 8.dp),
                )
            }

            // Single row: ranking tabs + Filter button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FeedRange.entries.forEach { range ->
                    FilterChipPill(
                        label = range.label,
                        active = vm.currentRange == range,
                        onClick = { vm.changeRange(range) },
                    )
                }
                FilterChipPill(
                    label = if (vm.activeFilterCount > 0) "筛选 · ${vm.activeFilterCount}" else "筛选",
                    active = vm.activeFilterCount > 0,
                    onClick = { showFilterSheet = true },
                )
            }

            // Waterfall grid
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = gridState,
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        val idx = visibleItems.indexOfFirst { it.id == item.id }
                        SimpleVideoCard(
                            item = item,
                            selectMode = vm.selectMode,
                            selected = item.id in vm.selectedIds,
                            isDownloading = item.id in vm.downloadingIds,
                            progress = vm.downloadProgressMap[item.id] ?: 0,
                            speed = vm.downloadSpeedMap[item.id] ?: 0L,
                            onClick = {
                                if (vm.selectMode) vm.toggleSelect(item.id)
                                else onNavigateToPlayer(visibleItems, idx)
                            },
                            onLongClick = { vm.toggleSelect(item.id) },
                        )
                    }

                    if (visibleItems.isNotEmpty()) {
                        item(span = { GridItemSpan(2) }) {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                when {
                                    vm.loadingMore -> CircularProgressIndicator(
                                        color = Accent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp),
                                    )
                                    vm.loadMoreError.isNotEmpty() -> Text(
                                        "加载失败，点击重试",
                                        color = TextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.clickable { vm.loadMore(isManualRetry = true) },
                                    )
                                    !vm.hasNext -> Text("到底啦", color = TextTertiary, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                if (visibleItems.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        when {
                            vm.loading -> CircularProgressIndicator(color = Accent)
                            vm.loadError.isNotEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(vm.loadError, color = TextSecondary, fontSize = 13.sp)
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = { vm.loadData() }, colors = ButtonDefaults.buttonColors(containerColor = Accent)) {
                                    Text("重试")
                                }
                            }
                            else -> Text("暂无符合条件的视频", color = TextTertiary, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        if (vm.selectMode || vm.selectedIds.isNotEmpty()) {
            FloatingSelectionDock(
                selectedCount = vm.selectedIds.size,
                allSelected = visibleItems.isNotEmpty() && visibleItems.all { it.id in vm.selectedIds },
                primaryLabel = if (vm.downloading) "停止下载" else "下载 (${vm.selectedIds.size})",
                primaryEnabled = vm.downloading || vm.selectedIds.isNotEmpty(),
                onCancel = { if (!vm.downloading) vm.toggleSelectMode() },
                onToggleAll = { vm.toggleSelectAllVisible() },
                onPrimary = { vm.downloadSelected() },
                extraActionLabel = "未下载",
                onExtraAction = { vm.selectUndownloadedVisible() },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    // Single unified filter sheet
    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            containerColor = Surface,
            contentColor = PureWhite,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 28.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("筛选", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = PureWhite)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "重置",
                            color = Accent,
                            fontSize = 13.sp,
                            modifier = Modifier.clickable { vm.clearFilters() }.padding(8.dp),
                        )
                        TextButton(onClick = { showFilterSheet = false }) { Text("完成", color = PureWhite) }
                    }
                }

                Text("分类", fontSize = 12.sp, color = TextSecondary)
                Spacer(Modifier.height(8.dp))
                ChipGrid(
                    items = WATERFALL_CATEGORIES.map { it.slug to it.label },
                    isActive = { (slug, _) -> vm.selectedCategory == slug },
                    onSelect = { (slug, _) -> vm.changeCategory(slug) },
                )

                Spacer(Modifier.height(16.dp))
                Text("排序", fontSize = 12.sp, color = TextSecondary)
                Spacer(Modifier.height(8.dp))
                ChipGrid(
                    items = WaterfallSort.entries.map { it.code to it.label },
                    isActive = { (code, _) -> vm.sortMode.code == code },
                    onSelect = { (code, _) -> WaterfallSort.fromCode(code).let { vm.changeSort(it) } },
                )

                Spacer(Modifier.height(16.dp))
                Text("最短时长", fontSize = 12.sp, color = TextSecondary)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "不限", 60 to "1分钟+", 180 to "3分钟+", 600 to "10分钟+").forEach { (sec, label) ->
                        FilterChipPill(
                            label = label,
                            active = vm.minDuration == sec,
                            onClick = { vm.changeMinDuration(sec) },
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { vm.toggleOnlyUndownloaded() }.padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("只看未下载", color = TextPrimary, fontSize = 14.sp)
                    Switch(
                        checked = vm.onlyUndownloaded,
                        onCheckedChange = { vm.toggleOnlyUndownloaded() },
                        colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChipGrid(
    items: List<Pair<String, String>>,
    isActive: (Pair<String, String>) -> Boolean,
    onSelect: (Pair<String, String>) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(4).forEach { rowItems ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                rowItems.forEach { pair ->
                    FilterChipPill(
                        label = pair.second,
                        active = isActive(pair),
                        onClick = { onSelect(pair) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SimpleVideoCard(
    item: MediaItem,
    selectMode: Boolean,
    selected: Boolean,
    isDownloading: Boolean,
    progress: Int,
    speed: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 5f)
                .clip(RoundedCornerShape(8.dp))
                .background(Surface)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            AsyncImage(
                model = item.thumbnail,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            // Duration bottom-right
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text(FormatUtils.fmtDuration(item.duration), color = PureWhite, fontSize = 10.sp)
            }

            // Download state bottom-left
            if (isDownloading) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    Text("${progress}%", color = PureWhite, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                    if (speed > 0) {
                        Text("${FormatUtils.fmtFileSize(speed)}/s", color = AccentCyan, fontSize = 9.sp)
                    }
                }
                LinearProgressIndicator(
                    progress = { (progress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.5.dp),
                    color = Accent,
                    trackColor = Color.Transparent,
                )
            } else if (item.downloaded) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(3.dp),
                ) {
                    Icon(Icons.Outlined.Check, "已下载", tint = Success, modifier = Modifier.size(12.dp))
                }
            }

            if (selectMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .size(21.dp)
                        .clip(CircleShape)
                        .background(if (selected) Accent else Color.Black.copy(alpha = 0.45f))
                        .border(1.2.dp, if (selected) Accent else PureWhite.copy(alpha = 0.8f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(Icons.Outlined.Check, null, tint = PureWhite, modifier = Modifier.size(13.dp))
                    }
                }
            }
        }

        Text(
            text = item.title,
            color = TextPrimary,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 5.dp, start = 1.dp, end = 1.dp),
        )
    }
}
