package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.NasLibraryEntry
import com.tw.downloader.viewmodel.NasLibrarySort
import com.tw.downloader.viewmodel.WaterfallViewModel

/** The NAS media library: everything it has downloaded or was given, without browsing folders. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NasLibraryScreen(vm: WaterfallViewModel, onBack: () -> Unit, onConnect: () -> Unit, onPlay: (List<VideoEntry>, Int) -> Unit) {
    val client = vm.nasDownloads
    val library = vm.nasLibrary
    val context = LocalContext.current
    val grid = rememberLazyGridState()
    var searching by rememberSaveable { mutableStateOf(library.query.isNotEmpty()) }
    var menu by remember { mutableStateOf<NasLibraryEntry?>(null) }
    var removing by remember { mutableStateOf(emptySet<String>()) }
    val entries = library.entries
    val selecting = library.selected.isNotEmpty()
    val canDelete = client.has("library_delete")
    LaunchedEffect(client.connectionVersion, client.capabilities) { library.open() }
    val nearEnd by remember { derivedStateOf {
        val layout = grid.layoutInfo
        layout.totalItemsCount > 0 && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 6
    } }
    LaunchedEffect(nearEnd, entries.size, library.loading) { if (nearEnd && entries.isNotEmpty()) library.more() }
    val order = library.sort to library.query
    var previous by remember { mutableStateOf(order) }
    LaunchedEffect(order) { if (previous != order) grid.scrollToItem(0); previous = order }
    fun closeSearch() { searching = false; library.search("") }
    BackHandler(selecting || searching) { if (selecting) library.clearSelection() else closeSearch() }

    menu?.let { entry ->
        val item = entry.item
        ActionSheet(entry.video.title, { menu = null }) {
            Text(listOf(item.author.takeIf { it.isNotBlank() }?.let { "@${it.trimStart('@')}" }.orEmpty(), FormatUtils.fmtFileSize(item.size),
                FormatUtils.fmtDuration(item.duration)).filter { it.isNotBlank() }.joinToString(" · "), color = TextSecondary,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp))
            ActionRow(AppIcons.Play, "播放") {
                menu = null
                onPlay(entries.map { it.video }, entries.indexOfFirst { it.item.key == item.key }.coerceAtLeast(0))
            }
            if (FormatUtils.safeHttpUrl(item.sourceUrl) != null) ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "打开原帖") {
                menu = null; openExternalUrl(context, item.sourceUrl)
            }
            if (canDelete) {
                ActionRow(AppIcons.Select, "批量选择") { menu = null; library.toggle(item.key) }
                ActionRow(Icons.Rounded.DeleteOutline, "从 NAS 删除", Error) { menu = null; removing = setOf(item.key) }
            }
        }
    }
    if (removing.isNotEmpty()) AlertDialog(onDismissRequest = { removing = emptySet() },
        title = { Text(if (removing.size == 1) "从 NAS 删除这个视频？" else "从 NAS 删除 ${removing.size} 个视频？") },
        text = { Text("视频文件和封面会从 NAS 上永久删除，无法撤销。手机上的喜欢和历史记录不受影响。") },
        confirmButton = { TextButton(onClick = { library.delete(removing); removing = emptySet() }) { Text("删除", color = Error) } },
        dismissButton = { TextButton(onClick = { removing = emptySet() }) { Text("取消", color = TextSecondary) } })

    Box(Modifier.fillMaxSize().background(Background)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (searching) SearchHeader(library.query, "搜索标题、作者或 ID", { library.search(it.take(120)) }, ::closeSearch)
            else Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                ToolButton(AppIcons.Back, "返回", action = onBack)
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text("NAS 媒体库", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    if (library.total > 0) Text("${library.total} 个视频", style = MaterialTheme.typography.bodySmall, color = TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (client.has("library")) ToolButton(AppIcons.Search, "搜索 NAS 媒体库") { searching = true }
            }
            if (!client.has("library")) {
                EmptyPanel(Icons.Rounded.VideoLibrary, if (client.connected) "需要更新 NAS 服务端" else "还没有连接 NAS",
                    if (client.connected) "当前版本没有媒体库接口，更新容器后即可使用。" else "配对后可以查看 NAS 上的全部视频。", "我的 NAS", onConnect)
                return@Column
            }
            FilterTabs(NasLibrarySort.entries.map { it.label }, library.sort.ordinal) { library.choose(NasLibrarySort.entries[it]) }
            PullToRefreshBox(library.loading && entries.isNotEmpty(), onRefresh = { library.refresh() }, modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    library.loading && entries.isEmpty() -> GridLoading()
                    entries.isEmpty() && library.error.isNotEmpty() -> EmptyPanel(Icons.Rounded.CloudOff, "无法读取 NAS 媒体库", library.error, "重试", { library.refresh() })
                    entries.isEmpty() && library.query.isNotBlank() -> EmptyPanel(Icons.Rounded.SearchOff, "没有匹配的视频", "换个关键词试试。", "清空搜索", ::closeSearch)
                    entries.isEmpty() -> EmptyPanel(Icons.Rounded.VideoLibrary, "NAS 上还没有视频", "推送到 NAS 的视频、定时下载和手动放入的文件都会出现在这里。", "刷新", { library.refresh() })
                    else -> LazyVerticalGrid(videoColumns(), state = grid, contentPadding = videoGridPadding, horizontalArrangement = videoGridGap,
                        verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(entries, key = { _, entry -> entry.item.key }) { index, entry ->
                            val item = entry.item
                            VideoCard(entry.video, vm.likes.isLiked(entry.video), { vm.likes.toggle(entry.video) },
                                onPlay = { onPlay(entries.map { it.video }, index) },
                                subtitle = listOf(item.author.takeIf { it.isNotBlank() }?.let { "@${it.trimStart('@')}" }.orEmpty(),
                                    FormatUtils.fmtFileSize(item.size)).filter { it.isNotBlank() }.joinToString(" · "),
                                selecting = selecting, checked = item.key in library.selected,
                                onSelect = if (canDelete) ({ library.toggle(item.key) }) else null, onMore = { menu = entry },
                                progress = vm.playbackHistory.find(entry.video)?.progress ?: 0f, modifier = Modifier.animateItem())
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                when {
                                    library.loadingMore -> CircularProgressIndicator(Modifier.size(24.dp), color = Accent, strokeWidth = 2.dp)
                                    library.error.isNotEmpty() -> TextButton(onClick = { library.more(manual = true) }) { Text("加载更多失败 · 重试") }
                                    library.hasNext -> TextButton(onClick = { library.more(manual = true) }) { Text("加载更多") }
                                    else -> Text("已显示全部视频", color = TextTertiary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(selecting, Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(240, easing = AppEaseOut)) { it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(200, easing = AppEaseOut)) { it } + fadeOut(tween(160))) {
            SelectionBar(library.selected.size, entries.isNotEmpty() && library.selected.size == entries.size, if (library.deleting) "删除中…" else "删除",
                library::clearSelection, library::selectAll, destructive = true, enabled = !library.deleting) { removing = library.selected }
        }
    }
}