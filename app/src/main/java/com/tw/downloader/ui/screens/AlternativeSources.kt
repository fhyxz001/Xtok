package com.tw.downloader.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.DiscoverySession
import com.tw.downloader.viewmodel.WaterfallViewModel

@Composable
internal fun SourcePickerTitle(session: DiscoverySession, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.clip(RoundedCornerShape(10.dp))
                .clickable { expanded = true }
                .heightIn(min = 48.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                session.source.label,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = "切换数据源",
                tint = TextSecondary,
                modifier = Modifier.padding(start = 2.dp).size(22.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = BackgroundElevated,
        ) {
            DiscoverySource.entries.forEach { source ->
                val selected = source == session.source
                DropdownMenuItem(
                    text = {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(source.label, color = if (selected) ActionInk else TextPrimary)
                            Text(when (source) {
                                DiscoverySource.PEKTINO -> "综合推荐与热门榜单"
                                DiscoverySource.TWI_IDOL -> "写真视频 · 下载榜与点赞榜"
                                DiscoverySource.TWI_CLIP -> "聚合视频 · 按热度、时长等排序"
                                DiscoverySource.SFM_COMPILE -> "独立动画视频来源"
                            }, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    trailingIcon = if (selected) {
                        { Icon(Icons.Rounded.Check, null, tint = Accent, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = {
                        expanded = false
                        session.select(source)
                    },
                )
            }
        }
    }
}

@Composable
internal fun AlternativeSources(
    vm: WaterfallViewModel,
    onSearch: () -> Unit,
    play: (List<MediaItem>, Int) -> Unit,
) {
    val session = vm.discovery
    val context = LocalContext.current
    val source = session.source
    var showInfo by remember(source) { mutableStateOf(false) }
    var showActions by remember(source) { mutableStateOf(false) }
    SheetHost(showActions.takeIf { it }) {
        ActionSheet(source.label, { showActions = false }) {
            ActionRow(Icons.Rounded.Info, "来源说明与原站") { showActions = false; showInfo = true }
            val loaded = vm.discoveryList
            if (loaded.isNotEmpty()) ActionRow(Icons.Rounded.CloudDownload, "把当前列表推送到 NAS", detail = "${loaded.size} 个") {
                showActions = false
                vm.pushToNas(loaded.map { it.toVideoEntry() })
            }
            ActionRow(AppIcons.Close, "关闭扩展来源", detail = "清空本次浏览列表") {
                showActions = false
                session.close()
            }
        }
    }
    SheetHost(showInfo.takeIf { it }) {
        val boardUrl = when (source) {
            DiscoverySource.TWI_IDOL -> session.idolBoard.webUrl
            DiscoverySource.TWI_CLIP -> session.clipBoard.url
            DiscoverySource.SFM_COMPILE -> session.sfmBoard.webUrl
            DiscoverySource.PEKTINO -> ""
        }
        val note = when (source) {
            DiscoverySource.TWI_IDOL -> "按下载量或点赞量浏览写真视频，数据来自 TwiIdol。播放后可查看视频时长。"
            DiscoverySource.TWI_CLIP -> "汇集多个来源的视频。≈ 表示估算点赞数，可在更多菜单中查询原帖。"
            DiscoverySource.SFM_COMPILE -> "此来源每次加载 8 条视频。若暂时无法访问，请稍后再试或切换来源。"
            DiscoverySource.PEKTINO -> ""
        }
        ActionSheet("${source.label} 说明", { showInfo = false }) {
            Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "在浏览器打开当前榜单") {
                showInfo = false; openExternalUrl(context, boardUrl)
            }
            ActionRow(Icons.Rounded.Info, "查看 ${source.label} 使用条款") {
                showInfo = false; openExternalUrl(context, source.terms)
            }
        }
    }
    TabPage {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = pageGutter, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourcePickerTitle(session, Modifier.weight(1f))
            if (session.accepted) {
                ToolButton(AppIcons.Search, "搜索当前来源列表", action = onSearch)
                val busy = when (source) {
                    DiscoverySource.TWI_IDOL -> session.idolLoading
                    DiscoverySource.TWI_CLIP -> session.loading
                    DiscoverySource.SFM_COMPILE -> session.sfmLoading
                    DiscoverySource.PEKTINO -> false
                }
                ToolButton(AppIcons.Refresh, "刷新", enabled = !busy) {
                    when (source) {
                        DiscoverySource.TWI_IDOL -> session.loadIdols(refresh = true)
                        DiscoverySource.TWI_CLIP -> session.loadClips(refresh = true)
                        DiscoverySource.SFM_COMPILE -> session.loadSfm(refresh = true)
                        DiscoverySource.PEKTINO -> Unit
                    }
                }
                ToolButton(AppIcons.More, "来源选项") { showActions = true }
            }
        }
        if (!session.accepted) {
            EmptyPanel(
                Icons.Rounded.VerifiedUser,
                "扩展来源 · 仅限成年人",
                "打开扩展来源须已满 18 岁、达到当地法定成年年龄且当地允许访问。请遵守各站条款，只保存获授权的内容。",
                "我符合条件，继续",
                session::accept,
            ) {
                TextButton(onClick = { openExternalUrl(context, source.terms) }) {
                    Text("查看 ${source.label} 使用条款")
                }
                TextButton(onClick = session::close) { Text("返回 Pektino") }
            }
        } else when (source) {
            DiscoverySource.TWI_IDOL -> IdolRanking(vm, play)
            DiscoverySource.TWI_CLIP -> ClipRanking(vm, play)
            DiscoverySource.SFM_COMPILE -> SimpleMediaFeed(
                vm = vm,
                tabs = SfmCompileBoard.entries.map { it.label },
                selectedTab = session.sfmBoard.ordinal,
                onSelectTab = { index -> session.showSfm(SfmCompileBoard.entries[index]) },
                rawItems = session.sfmItems,
                loading = session.sfmLoading,
                error = session.sfmError,
                hasMore = session.sfmNextPage != null,
                onLoad = { refresh -> session.loadSfm(refresh) },
                play = play,
            )
            DiscoverySource.PEKTINO -> Unit
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.ClipRanking(
    vm: WaterfallViewModel,
    play: (List<MediaItem>, Int) -> Unit,
) {
    val session = vm.discovery
    val context = LocalContext.current
    val board = session.clipBoard
    val sort = session.clipSort
    val grid = rememberLazyGridState()
    val swipe = rememberTabSwipe()
    var previousBoard by remember { mutableStateOf(board to sort) }
    LaunchedEffect(board, sort) {
        val current = board to sort
        if (previousBoard != current) grid.scrollToItem(0)
        previousBoard = current
    }

    SectionTabs(ClipBoard.entries.map { it.label }, board.ordinal, swipe) { index ->
        val next = ClipBoard.entries[index]
        if (next != board) session.showClips(next, sort)
    }

    if (board.supportsSort) {
        LazyRow(
            Modifier.fillMaxWidth().selectableGroup(),
            contentPadding = PaddingValues(horizontal = pageGutter),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(ClipSort.entries) { option ->
                FilterChipPill(option.label, option == sort) { session.changeClipSort(option) }
            }
        }
    }

    val page = session.clips
    val playItems by remember(session) { derivedStateOf {
        session.clips?.items.orEmpty()
            .map { it to vm.withHistory(it.toMediaItem()) }
            .filterNot { (_, media) -> media.ignored || media.authorRelation == AuthorRelation.BLOCK }
    } }
    val clipRows = remember(playItems) { playItems.map { it.first } }
    val mediaRows = remember(playItems) { playItems.map { it.second } }

    val nearEnd by remember {
        derivedStateOf {
            val layout = grid.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 5
        }
    }
    LaunchedEffect(nearEnd, board, sort, clipRows.size, session.loading, session.error, page?.nextOffset) {
        if (nearEnd && clipRows.isNotEmpty() && !session.loading && session.error.isBlank() && page?.nextOffset != null) {
            session.loadClips()
        }
    }

    var menu by remember(board, sort) { mutableStateOf<RankedClip?>(null) }
    SheetHost(menu) { staleClip ->
        val clip = session.clips?.items?.firstOrNull { it.id == staleClip.id && it.clipId == staleClip.clipId } ?: staleClip
        val media = vm.withHistory(clip.toMediaItem())
        val video = media.toVideoEntry()
        ActionSheet(media.title, { menu = null }) {
            val download = vm.downloadState(media.id, media.urlCd)
            ActionRow(download.stage.icon, download.stage.action) { vm.downloadToPhone(video); menu = null }
            if (vm.canUseNas(video)) ActionRow(Icons.Rounded.CloudDownload, "下载到 NAS",
                detail = if (vm.nasMedia.has(video.id)) "NAS 已有" else "") { vm.downloadOnNas(video); menu = null }
            ActionRow(Icons.Rounded.WatchLater, if (vm.inLater(video)) "从稍后再看移除" else "稍后再看") { vm.toggleLater(video); menu = null }
            if (clip.tweetUrl.isNotEmpty()) {
                ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "打开 X 原帖") {
                    menu = null; openExternalUrl(context, clip.tweetUrl)
                }
            } else {
                val resolving = clip.clipId in session.resolvingClipIds
                ActionRow(Icons.Rounded.Link, if (resolving) "正在查询原帖…" else "查询 X 原帖链接") {
                    if (!resolving) session.resolveClipSource(clip, vm::showToast)
                }
            }
            ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "在 TwiClip 网页打开") {
                menu = null; openExternalUrl(context, clip.detailUrl)
            }
            if (clip.author.isNotEmpty()) {
                val followed = vm.relation(clip.author) == AuthorRelation.FOLLOW
                ActionRow(Icons.Rounded.PersonAdd, if (followed) "取消关注" else "关注 @${clip.author}") {
                    vm.setAuthorRelation(
                        clip.author,
                        if (followed) AuthorRelation.NONE else AuthorRelation.FOLLOW,
                    )
                    menu = null
                }
                ActionRow(Icons.Rounded.Block, "屏蔽 @${clip.author}") {
                    vm.setAuthorRelation(clip.author, AuthorRelation.BLOCK); menu = null
                }
            }
            if (!media.downloaded) {
                ActionRow(
                    Icons.Rounded.VisibilityOff,
                    if (media.ignored) "恢复显示" else "不感兴趣",
                    TextSecondary,
                ) { vm.toggleIgnore(media); menu = null }
            }
            ActionRow(Icons.Rounded.Flag, "举报或申请移除") {
                menu = null; openExternalUrl(context, "https://twiclip.app/content-policy.html")
            }
        }
    }

    PullToRefreshBox(
        isRefreshing = session.loading && clipRows.isNotEmpty(),
        onRefresh = { session.loadClips(refresh = true) },
        modifier = Modifier.weight(1f).fillMaxWidth()
            .swipeTabs(swipe, board.ordinal, ClipBoard.entries.size) { session.showClips(ClipBoard.entries[it], sort) },
    ) {
        when {
            session.loading && clipRows.isEmpty() -> GridLoading()
            clipRows.isEmpty() && session.error.isNotBlank() -> EmptyPanel(
                Icons.Rounded.CloudOff,
                "暂时无法加载",
                session.error,
                "重试",
                { session.loadClips() },
            )
            clipRows.isEmpty() -> EmptyPanel(
                Icons.Rounded.SearchOff,
                "暂无可显示的条目",
                "可以切换榜单或稍后再试。",
                if (page?.nextOffset != null) "加载下一页" else "刷新",
                { session.loadClips(refresh = page?.nextOffset == null) },
            )
            else -> key(board, sort) {
                LazyVerticalGrid(
                    videoColumns(),
                    state = grid,
                    contentPadding = videoGridPadding,
                    horizontalArrangement = videoGridGap,
                    verticalArrangement = gridGap,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(clipRows, key = { _, clip -> clip.id }) { index, clip ->
                        val media = mediaRows[index]
                        val video = remember(media) { media.toVideoEntry() }
                        val status = when {
                            media.downloaded -> "已下载"
                            media.url in session.unavailable -> "链接失效"
                            else -> vm.downloadBadge(media) ?: "#${clip.rank}"
                        }
                        val meta = listOfNotNull(
                            clip.author.takeIf { it.isNotBlank() }?.let { "@$it" },
                            clip.likes?.let { "${if (clip.estimated) "≈" else ""}${FormatUtils.fmtCount(it)} 赞" },
                        ).joinToString(" · ")
                        VideoCard(
                            video = video,
                            liked = vm.likes.isLiked(video),
                            onLike = { vm.likes.toggle(video) },
                            onPlay = { play(mediaRows, index) },
                            subtitle = meta,
                            badge = status,
                            onMore = { menu = clip },
                            progress = vm.playbackHistory.find(video)?.progress ?: 0f,
                            modifier = Modifier.animateItem(),
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (session.error.isNotBlank()) {
                                Text(session.error, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                            when {
                                session.loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                page?.nextOffset != null -> TextButton(onClick = { session.loadClips() }) {
                                    Text("加载更多")
                                }
                                else -> Text("已显示全部条目", color = TextTertiary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.SimpleMediaFeed(
    vm: WaterfallViewModel,
    tabs: List<String>,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    rawItems: List<MediaItem>,
    loading: Boolean,
    error: String,
    hasMore: Boolean,
    onLoad: (refresh: Boolean) -> Unit,
    play: (List<MediaItem>, Int) -> Unit,
) {
    val session = vm.discovery
    val grid = rememberLazyGridState()
    val swipe = rememberTabSwipe()
    var menu by remember(selectedTab) { mutableStateOf<MediaItem?>(null) }
    SheetHost(menu) { FeedMenu(vm, it, idol = true) { menu = null } }
    var previousBoard by remember { mutableStateOf(selectedTab) }
    LaunchedEffect(selectedTab) {
        val current = selectedTab
        if (previousBoard != current) grid.scrollToItem(0)
        previousBoard = current
    }

    SectionTabs(tabs, selectedTab, swipe) { index ->
        if (index != selectedTab) onSelectTab(index)
    }

    val mediaRows by remember(rawItems) { derivedStateOf {
        rawItems.map(vm::withHistory).filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
    } }

    val nearEnd by remember {
        derivedStateOf {
            val layout = grid.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 5
        }
    }
    LaunchedEffect(nearEnd, selectedTab, mediaRows.size, loading, error, hasMore) {
        if (nearEnd && mediaRows.isNotEmpty() && !loading && error.isBlank() && hasMore) {
            onLoad(false)
        }
    }

    PullToRefreshBox(
        isRefreshing = loading && mediaRows.isNotEmpty(),
        onRefresh = { onLoad(true) },
        modifier = Modifier.weight(1f).fillMaxWidth().swipeTabs(swipe, selectedTab, tabs.size, onChoose = onSelectTab),
    ) {
        when {
            loading && mediaRows.isEmpty() -> GridLoading()
            mediaRows.isEmpty() && error.isNotBlank() -> EmptyPanel(
                Icons.Rounded.CloudOff,
                "暂时无法加载",
                error,
                "重试",
                { onLoad(true) },
            )
            mediaRows.isEmpty() -> EmptyPanel(
                Icons.Rounded.SearchOff,
                "暂无可显示的条目",
                "可以切换榜单或稍后再试。",
                "刷新",
                { onLoad(true) },
            )
            else -> key(selectedTab) {
                LazyVerticalGrid(
                    videoColumns(),
                    state = grid,
                    contentPadding = videoGridPadding,
                    horizontalArrangement = videoGridGap,
                    verticalArrangement = gridGap,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(mediaRows, key = { _, item -> item.id }) { index, media ->
                        val video = remember(media) { media.toVideoEntry() }
                        val status = when {
                            media.downloaded -> "已下载"
                            media.url in session.unavailable -> "链接失效"
                            else -> vm.downloadBadge(media)
                        }
                        val meta = listOfNotNull(
                            media.tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" },
                            media.favorite?.let { "${FormatUtils.fmtCount(it)} 赞" },
                            media.pv?.let { "${FormatUtils.fmtCount(it)} 播" },
                        ).joinToString(" · ")
                        VideoCard(
                            video = video,
                            liked = vm.likes.isLiked(video),
                            onLike = { vm.likes.toggle(video) },
                            onPlay = { play(mediaRows, index) },
                            subtitle = meta,
                            badge = status.orEmpty(),
                            onMore = { menu = media },
                            progress = vm.playbackHistory.find(video)?.progress ?: 0f,
                            modifier = Modifier.animateItem(),
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (error.isNotBlank()) {
                                Text(error, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                            when {
                                loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                hasMore -> TextButton(onClick = { onLoad(false) }) { Text("加载更多") }
                                else -> Text("已显示全部条目", color = TextTertiary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
