package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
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
internal fun SourcePickerTitle(session: DiscoverySession) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(10.dp))
                .clickable { expanded = true }
                .heightIn(min = 40.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                session.source.label,
                style = MaterialTheme.typography.headlineLarge,
                color = TextPrimary,
                maxLines = 1,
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
                        Text(
                            source.label,
                            color = if (selected) Accent else TextPrimary,
                        )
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
    onDownloads: () -> Unit,
    play: (List<MediaItem>, Int) -> Unit,
) {
    val session = vm.discovery
    val context = LocalContext.current
    val source = session.source
    var showInfo by remember(source) { mutableStateOf(false) }
    BackHandler { session.select(DiscoverySource.PEKTINO) }
    if (showInfo) {
        val boardUrl = when (source) {
            DiscoverySource.TWI_IDOL -> session.idolBoard.webUrl
            DiscoverySource.TWI_CLIP -> session.clipBoard.url
            DiscoverySource.IWARA -> session.iwaraBoard.webUrl
            DiscoverySource.SFM_COMPILE -> session.sfmBoard.webUrl
            DiscoverySource.RULE34_VIDEO -> session.r34Board.webUrl
            DiscoverySource.PEKTINO -> ""
        }
        val note = when (source) {
            DiscoverySource.TWI_IDOL -> "TwiIdol 日本偶像/写真垂直补充池，列表直含 mp4；站内下载/点赞计数不冒充 X 原生播放/点赞数，播放就绪后自动回填时长。"
            DiscoverySource.TWI_CLIP -> "TwiClip 多上游聚合池，点击卡片按需 302 跳转至 video.twimg.com 播放；≈ 表示估算点赞，原帖链接在菜单内按需查询。"
            DiscoverySource.IWARA -> "Iwara 3D/MMD 创作者源头站（apiq.iwara.tv），横屏 16:9；点击播放时在本机现算 X-Version 签名解析直链（不落盘）。"
            DiscoverySource.SFM_COMPILE -> "SFMCompile（sfmcompile.club）WordPress HTML 解析，每页 8 条，列表页直含自托管 mp4 链接；前置 Sucuri，请勿频繁刷新。"
            DiscoverySource.RULE34_VIDEO -> "Rule34Video KVS 风格异步 HTML 列表，点击播放时本机懒解析详情页 flashvars 获取绑定 IP 的 mp4 直链（缓存 ≤2h）。"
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
            SourcePickerTitle(session)
            Spacer(Modifier.weight(1f))
            if (session.accepted) {
                val busy = when (source) {
                    DiscoverySource.TWI_IDOL -> session.idolLoading
                    DiscoverySource.TWI_CLIP -> session.loading
                    DiscoverySource.IWARA -> session.iwaraLoading
                    DiscoverySource.SFM_COMPILE -> session.sfmLoading
                    DiscoverySource.RULE34_VIDEO -> session.r34Loading
                    DiscoverySource.PEKTINO -> false
                }
                ToolButton(Icons.Rounded.Refresh, "刷新", enabled = !busy) {
                    when (source) {
                        DiscoverySource.TWI_IDOL -> session.loadIdols(refresh = true)
                        DiscoverySource.TWI_CLIP -> session.loadClips(refresh = true)
                        DiscoverySource.IWARA -> session.loadIwara(refresh = true)
                        DiscoverySource.SFM_COMPILE -> session.loadSfm(refresh = true)
                        DiscoverySource.RULE34_VIDEO -> session.loadR34(refresh = true)
                        DiscoverySource.PEKTINO -> Unit
                    }
                }
                ToolButton(Icons.Rounded.Download, "下载管理", action = onDownloads)
                ToolButton(Icons.Rounded.Info, "数据源说明与原站") { showInfo = true }
                ToolButton(Icons.Rounded.Close, "关闭扩展源并清空本次浏览列表", action = session::close)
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
            DiscoverySource.IWARA -> SimpleMediaFeed(
                vm = vm,
                tabs = IwaraBoard.entries.map { it.label },
                selectedTab = session.iwaraBoard.ordinal,
                onSelectTab = { index -> session.showIwara(IwaraBoard.entries[index]) },
                rawItems = session.iwaraItems,
                loading = session.iwaraLoading,
                error = session.iwaraError,
                hasMore = session.iwaraNextPage != null,
                onLoad = { refresh -> session.loadIwara(refresh) },
                play = play,
            )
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
            DiscoverySource.RULE34_VIDEO -> SimpleMediaFeed(
                vm = vm,
                tabs = Rule34VideoBoard.entries.map { it.label },
                selectedTab = session.r34Board.ordinal,
                onSelectTab = { index -> session.showR34(Rule34VideoBoard.entries[index]) },
                rawItems = session.r34Items,
                loading = session.r34Loading,
                error = session.r34Error,
                hasMore = session.r34NextPage != null,
                onLoad = { refresh -> session.loadR34(refresh) },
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
    LaunchedEffect(board, sort) { grid.scrollToItem(0) }

    SectionTabs(ClipBoard.entries.map { it.label }, board.ordinal) { index ->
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
    val playItems = page?.items.orEmpty()
        .map { it to vm.withHistory(it.toMediaItem()) }
        .filterNot { (_, media) -> media.ignored || media.authorRelation == AuthorRelation.BLOCK }
    val clipRows = playItems.map { it.first }
    val mediaRows = playItems.map { it.second }

    val nearEnd by remember {
        derivedStateOf {
            val layout = grid.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 5
        }
    }
    LaunchedEffect(nearEnd, board, sort, clipRows.size, session.loading, page?.nextOffset) {
        if (nearEnd && clipRows.isNotEmpty() && !session.loading && page?.nextOffset != null) {
            session.loadClips()
        }
    }

    var menu by remember(board, sort) { mutableStateOf<RankedClip?>(null) }
    menu?.let { clip ->
        val media = vm.withHistory(clip.toMediaItem())
        val video = media.toVideoEntry()
        ActionSheet(media.title, { menu = null }) {
            SaveActions(vm, video) { menu = null }
            if (!media.downloaded) {
                ActionRow(
                    Icons.Rounded.Download,
                    if (vm.downloadProgress(media.id) != null) "暂停下载" else "下载到本地",
                ) { vm.downloadSingle(video); menu = null }
            }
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
        modifier = Modifier.weight(1f).fillMaxWidth(),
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
                    contentPadding = gridPadding,
                    horizontalArrangement = gridGap,
                    verticalArrangement = gridGap,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(clipRows, key = { _, clip -> clip.id }) { index, clip ->
                        val media = mediaRows[index]
                        val video = remember(media) { media.toVideoEntry() }
                        val status = when {
                            media.downloaded -> "已下载"
                            media.url in session.unavailable -> "链接失效"
                            else -> vm.downloadProgress(media.id)?.let { "下载 ${it.percent}%" } ?: "#${clip.rank}"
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
    LaunchedEffect(selectedTab) { grid.scrollToItem(0) }

    SectionTabs(tabs, selectedTab) { index ->
        if (index != selectedTab) onSelectTab(index)
    }

    val mediaRows = rawItems
        .map(vm::withHistory)
        .filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }

    val nearEnd by remember {
        derivedStateOf {
            val layout = grid.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 5
        }
    }
    LaunchedEffect(nearEnd, selectedTab, mediaRows.size, loading, hasMore) {
        if (nearEnd && mediaRows.isNotEmpty() && !loading && hasMore) {
            onLoad(false)
        }
    }

    PullToRefreshBox(
        isRefreshing = loading && mediaRows.isNotEmpty(),
        onRefresh = { onLoad(true) },
        modifier = Modifier.weight(1f).fillMaxWidth(),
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
                    contentPadding = gridPadding,
                    horizontalArrangement = gridGap,
                    verticalArrangement = gridGap,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(mediaRows, key = { _, item -> item.id }) { index, media ->
                        val video = remember(media) { media.toVideoEntry() }
                        val status = when {
                            media.downloaded -> "已下载"
                            media.url in session.unavailable -> "链接失效"
                            else -> vm.downloadProgress(media.id)?.let { "下载 ${it.percent}%" }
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
                            onMore = null,
                            progress = vm.playbackHistory.find(video)?.progress ?: 0f,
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
