package com.tw.downloader.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.repository.IdolBoard
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.TextSecondary
import com.tw.downloader.ui.theme.TextTertiary
import com.tw.downloader.viewmodel.WaterfallViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.IdolRanking(
    vm: WaterfallViewModel,
    play: (List<MediaItem>, Int) -> Unit,
) {
    val session = vm.discovery
    val board = session.idolBoard
    val grid = rememberLazyGridState()
    val swipe = rememberTabSwipe()
    var previousBoard by remember { mutableStateOf(board) }
    LaunchedEffect(board) {
        val current = board
        if (previousBoard != current) grid.scrollToItem(0)
        previousBoard = current
    }

    SectionTabs(IdolBoard.entries.map { it.label }, board.ordinal, swipe) { index ->
        val next = IdolBoard.entries[index]
        if (next != board) session.showIdols(next)
        else if (next.isRandom) session.loadIdols(refresh = true)
    }

    // Merging the history is not cheap. Repeat it when the list or the history changes, not for every badge or like.
    val items by remember(session) { derivedStateOf {
        session.idols.map(vm::withHistory).filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
    } }

    val nearEnd by remember {
        derivedStateOf {
            val layout = grid.layoutInfo
            layout.totalItemsCount > 0 &&
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, board, items.size, session.idolLoading, session.idolError, session.idolNextCursor) {
        if (nearEnd && !board.isRandom && items.isNotEmpty() && !session.idolLoading && session.idolError.isBlank() && session.idolNextCursor != null) {
            session.loadIdols()
        }
    }

    var menu by remember(board) { mutableStateOf<MediaItem?>(null) }
    SheetHost(menu) { item -> FeedMenu(vm, item, idol = true) { menu = null } }

    PullToRefreshBox(
        isRefreshing = session.idolLoading && items.isNotEmpty(),
        onRefresh = { session.loadIdols(refresh = true) },
        modifier = Modifier.weight(1f).fillMaxWidth()
            .swipeTabs(swipe, board.ordinal, IdolBoard.entries.size) { session.showIdols(IdolBoard.entries[it]) },
    ) {
        when {
            session.idolLoading && items.isEmpty() -> GridLoading()
            items.isEmpty() && session.idolError.isNotBlank() -> EmptyPanel(
                Icons.Rounded.CloudOff,
                "暂时无法加载",
                session.idolError,
                "重试",
                { session.loadIdols(refresh = true) },
            )
            items.isEmpty() -> EmptyPanel(
                Icons.Rounded.VisibilityOff,
                "暂无可显示的视频",
                "可切换其他榜单或稍后再试。",
                "刷新",
                { session.loadIdols(refresh = true) },
            )
            else -> key(board) {
                LazyVerticalGrid(
                    videoColumns(),
                    state = grid,
                    contentPadding = videoGridPadding,
                    horizontalArrangement = videoGridGap,
                    verticalArrangement = gridGap,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                        val video = remember(item) { item.toVideoEntry() }
                        val status = when {
                            item.downloaded -> "已下载"
                            item.url in session.unavailable -> "链接失效"
                            else -> vm.downloadBadge(item) ?: "#${index + 1}"
                        }
                        val subtitle = item.tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" }.orEmpty()
                        VideoCard(
                            video = video,
                            liked = vm.likes.isLiked(video),
                            onLike = { vm.likes.toggle(video) },
                            onPlay = { play(items, index) },
                            subtitle = subtitle,
                            badge = status,
                            onMore = { menu = item },
                            progress = vm.playbackHistory.find(video)?.progress ?: 0f,
                            modifier = Modifier.animateItem(),
                        )
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (session.idolError.isNotBlank()) {
                                Text(session.idolError, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                            when {
                                session.idolLoading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                board.isRandom -> TextButton(onClick = { session.loadIdols(refresh = true) }) {
                                    Text("换一批")
                                }
                                session.idolNextCursor != null -> TextButton(onClick = { session.loadIdols() }) {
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
