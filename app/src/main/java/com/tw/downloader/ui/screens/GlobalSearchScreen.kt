package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.matchesDiscovery
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.*

@Composable
private fun highlight(value: String, words: List<String>) = buildAnnotatedString {
    append(value)
    for (term in words) {
        var index = value.indexOf(term, ignoreCase = true)
        while (index >= 0) {
            addStyle(SpanStyle(color = ActionInk), index, index + term.length)
            index = value.indexOf(term, index + term.length, ignoreCase = true)
        }
    }
}

@Composable
internal fun GlobalSearchScreen(vm: WaterfallViewModel, nas: NasViewModel, back: () -> Unit,
                                initialAuthor: String, fromDiscovery: Boolean, play: (VideoEntry, List<VideoEntry>) -> Unit) {
    val privateMode = vm.playbackHistory.incognito
    val scope = rememberCoroutineScope()
    val scopes = remember(fromDiscovery) {
        SearchScope.entries.filterNot { it == SearchScope.SAVED || (!fromDiscovery && it == SearchScope.CURRENT) }
    }
    val primary = fromDiscovery && vm.discovery.source == DiscoverySource.PEKTINO
    val initialText = if (primary) vm.searchQuery else initialAuthor
    var query by if (privateMode) remember { mutableStateOf(initialText) } else rememberSaveable { mutableStateOf(initialText) }
    var tab by rememberSaveable { mutableStateOf(when {
        initialAuthor.isNotBlank() -> SearchScope.AUTHOR
        fromDiscovery -> SearchScope.CURRENT
        else -> SearchScope.ALL
    }) }
    val currentOnly = tab == SearchScope.CURRENT
    val current = if (fromDiscovery) vm.discoveryList else emptyList()
    val words = remember(query) { searchTerms(query) }
    val store = vm.library
    val library = store.state
    var indexed by remember { mutableStateOf(emptyList<VideoEntry>()) }
    var reading by remember { mutableStateOf(true) }
    var indexError by remember { mutableStateOf(false) }
    var openedIndex by remember { mutableStateOf(false) }
    LaunchedEffect(currentOnly) { if (!currentOnly) openedIndex = true }
    LaunchedEffect(openedIndex) {
        if (!openedIndex) return@LaunchedEffect
        vm.loadLocalVideos()
        try { indexed = vm.catalog.read() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { indexError = true }
        finally { reading = false }
    }
    val local = vm.localItems
    val nasConnections = nas.connections
    val nasIndexes = nasConnections.map { nas.media[it] }
    var nasIndex by remember(nasConnections) { mutableStateOf(emptyList<VideoEntry>()) }
    LaunchedEffect(openedIndex, nasConnections, nasIndexes) {
        if (!openedIndex) return@LaunchedEffect
        nasIndex = withContext(Dispatchers.Default) { nas.media.allVideos(nasConnections) }
    }
    val catalog: List<VideoEntry> = if (currentOnly) emptyList() else remember(nasIndex, indexed, current, vm.onlineItems, nas.entries, nas.connection, vm.likes.records, vm.playbackHistory.records, vm.completedDownloads) {
        (current + vm.onlineItems).map { it.toVideoEntry() } + nas.playableEntries.mapNotNull(nas::videoEntry) + nasIndex + indexed +
            vm.likes.records.map { it.video } + vm.playbackHistory.records.map { it.video } +
            vm.completedDownloads.filter { it.url.isNotBlank() }.map {
                VideoEntry(id = it.id, src = it.url, title = it.title, poster = it.thumbnail, tweetAccount = it.tweetAccount,
                    urlCd = it.urlCd, durationSec = it.duration, authorUrl = it.authorUrl, tweetUrl = it.tweetUrl)
            }
    }
    var hits by remember { mutableStateOf(emptyList<SearchHit>()) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query, tab, current, catalog, local, library.albums) {
        hits = emptyList()
        searching = words.isNotEmpty()
        if (!searching) return@LaunchedEffect
        delay(160)
        val text = query
        val category = tab
        hits = withContext(Dispatchers.Default) {
            if (category == SearchScope.CURRENT) current.asSequence()
                .filter { it.matchesDiscovery(text) }
                .map { SearchHit(it.toVideoEntry(), "", emptyList()) }
                .distinctBy { it.video.likeKey }.toList()
            else searchLibrary(text, category, library, local, catalog)
        }
        searching = false
    }
    val authors = if (tab == SearchScope.ALL) vm.follows.filter { author ->
        words.all { author.handle.contains(it, true) || author.note.contains(it, true) }
    } else emptyList()
    fun save() {
        val text = query
        if (!privateMode && words.isNotEmpty()) store.update { it.rememberSearch(text, privateMode) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        val hint = when (tab) {
            SearchScope.CURRENT -> if (fromDiscovery) "搜索 ${vm.discovery.source.label} 当前发现列表：标题、ID 或 @作者"
                else "搜索当前列表：标题、ID 或 @作者"
            SearchScope.AUTHOR -> "全局搜索 · 已收录的作者账号"
            SearchScope.NAS -> "全局搜索 · NAS 文件名或路径"
            SearchScope.LOCAL -> "全局搜索 · 本地视频标题、文件名"
            SearchScope.ONLINE -> "全局搜索 · 已收录的在线视频"
            else -> "全局搜索 · 视频、作者、文件名"
        }
        SearchHeader(query, hint, { query = it.take(120) }, back, ::save)
        SectionTabs(scopes.map { it.label }, scopes.indexOf(tab)) { tab = scopes[it] }
        if (words.isEmpty()) {
            LazyColumn(contentPadding = gridPadding) {
                item {
                    val detail = if (currentOnly) "只搜索 ${vm.discovery.source.label} 当前已加载的 ${current.size} 个视频。切换到「全部」可搜索本机索引。"
                        else "仅搜索已收录的内容，不进行远程全站搜索。用空格组合多个关键词。"
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    if (indexError) Text("在线索引暂时无法读取", color = Error)
                    if (!currentOnly && indexed.isNotEmpty()) TextButton(onClick = {
                        scope.launch {
                            try {
                                vm.catalog.clear()
                                indexed = emptyList()
                                vm.showToast("已清空在线索引，不影响当前列表、喜欢和历史")
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { vm.showToast("清空索引失败") }
                        }
                    }) { Text("清空在线索引 · "+indexed.size+" 条") }
                    if (privateMode) Text("无痕模式 · 不记录本次搜索", color = ActionInk)
                }
                if (!privateMode && library.recent.isNotEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("最近搜索", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = { store.update { it.copy(recent = emptyList()) } }) { Text("清空") }
                        }
                    }
                    items(library.recent) { term -> ActionRow(AppIcons.Search, term) { query = term } }
                }
            }
        } else if (searching || (!currentOnly && (reading || vm.localLoading))) {
            SearchResultSkeleton()
        } else if (hits.isEmpty() && authors.isEmpty()) {
            EmptyPanel(Icons.Rounded.SearchOff, "未找到结果",
                if (currentOnly) "当前列表没有匹配的视频。" else "仅搜索已索引或可用的内容。试试其他关键词或分类。",
                if (tab == SearchScope.ALL) "清空关键词" else "搜索全部", {
                    if (tab == SearchScope.ALL) query = "" else tab = SearchScope.ALL
                }) {
                if (currentOnly && primary && vm.hasNext) {
                    if (vm.loadMoreError.isNotEmpty()) Text(vm.loadMoreError, color = TextSecondary)
                    TextButton(onClick = { vm.loadMore(true) }, enabled = !vm.loadingMore) {
                        Text(if (vm.loadingMore) "加载中…" else "加载下一页并搜索")
                    }
                }
            }
        } else key(tab, query) {
            val playlist = remember(hits) { hits.map { it.video } }
            LazyColumn(contentPadding = gridPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(authors) { author -> ActionRow(AppIcons.Profile, "@${author.displayHandle}", detail = author.note) {
                    save(); query = author.handle; tab = SearchScope.AUTHOR
                } }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${hits.size} 个视频 · " + if (currentOnly) "当前列表" else "仅本机索引",
                            color = TextSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        if (currentOnly && primary) TextButton(onClick = {
                            save(); vm.updateSearchQuery(query.trim()); back()
                        }) { Text("在发现页筛选") }
                    }
                }
                items(hits, key = { it.video.likeKey }) { hit ->
                    val video = hit.video
                    Row(Modifier.fillMaxWidth().clip(posterShape).background(Surface).clickable {
                        save(); play(video, playlist)
                    }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        VideoPoster(video.poster.ifBlank { vm.localThumbOverrides[video.src].orEmpty() }, Modifier.size(58.dp, 78.dp).clip(posterShape))
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(highlight(video.title.ifBlank { video.id }, words), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val detail = listOf(video.source.label, video.tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" }.orEmpty(),
                                hit.file, video.id, video.urlCd).filter { it.isNotBlank() }.distinct()
                            Text(highlight(detail.joinToString(" · "), words), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = TextTertiary)
                        }
                    }
                }
            }
        }
    }
}
