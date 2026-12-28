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
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.*

@Composable
private fun highlight(value: String, words: List<String>) = buildAnnotatedString {
    append(value)
    for (term in words) {
        var index = value.indexOf(term, ignoreCase = true)
        while (index >= 0) {
            addStyle(SpanStyle(color = Accent), index, index + term.length)
            index = value.indexOf(term, index + term.length, ignoreCase = true)
        }
    }
}

@Composable
internal fun GlobalSearchScreen(vm: WaterfallViewModel, nas: NasViewModel, back: () -> Unit,
                                openAlbum: (String) -> Unit, play: (VideoEntry, List<VideoEntry>) -> Unit) {
    val privateMode = vm.playbackHistory.incognito
    val scope = rememberCoroutineScope()
    var query by if (privateMode) remember { mutableStateOf("") } else rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(SearchScope.ALL) }
    val words = remember(query) { searchTerms(query) }
    val store = vm.library
    val library = store.state
    var indexed by remember { mutableStateOf(emptyList<VideoEntry>()) }
    var reading by remember { mutableStateOf(true) }
    var indexError by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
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
    LaunchedEffect(nasConnections, nasIndexes) {
        nasIndex = withContext(Dispatchers.Default) { nas.media.allVideos(nasConnections) }
    }
    val catalog = remember(nasIndex, indexed, vm.items, nas.entries, nas.connection, vm.likes.records, vm.playbackHistory.records, vm.completedDownloads) {
        vm.items.map { it.toVideoEntry() } + nas.playableEntries.mapNotNull(nas::videoEntry) + nasIndex + indexed +
            vm.likes.records.map { it.video } + vm.playbackHistory.records.map { it.video } +
            vm.completedDownloads.filter { it.url.isNotBlank() }.map {
                VideoEntry(id = it.id, src = it.url, title = it.title, poster = it.thumbnail, tweetAccount = it.tweetAccount,
                    urlCd = it.urlCd, durationSec = it.duration, authorUrl = it.authorUrl, tweetUrl = it.tweetUrl)
            }
    }
    var hits by remember { mutableStateOf(emptyList<SearchHit>()) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query, tab, catalog, local, library.albums) {
        hits = emptyList()
        searching = words.isNotEmpty()
        if (!searching) return@LaunchedEffect
        delay(160)
        val text = query
        val category = tab
        hits = withContext(Dispatchers.Default) { searchLibrary(text, category, library, local, catalog) }
        searching = false
    }
    val albums = if (tab == SearchScope.ALL || tab == SearchScope.SAVED) library.albums.filter { album ->
        words.all { album.name.contains(it, true) }
    } else emptyList()
    val authors = if (tab == SearchScope.ALL || tab == SearchScope.AUTHOR) (vm.follows + vm.blocks).filter { author ->
        words.all { author.handle.contains(it, true) || author.note.contains(it, true) }
    } else emptyList()
    fun save() {
        val text = query
        if (!privateMode && words.isNotEmpty()) store.update { it.rememberSearch(text, privateMode) }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        SearchHeader(query, "全局搜索 · 视频、作者、文件名、合集", { query = it.take(120) }, back, ::save)
        SectionTabs(SearchScope.entries.map { it.label }, tab.ordinal) { tab = SearchScope.entries[it] }
        if (words.isEmpty()) {
            LazyColumn(contentPadding = gridPadding) {
                item {
                    Text("搜索已索引的在线内容、本地文件夹、NAS 媒体库、当前目录及已保存的视频，不是远程全站搜索。空格可组合多个关键词。",
                        style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    if (indexError) Text("在线索引暂时无法读取", color = Amber)
                    if (indexed.isNotEmpty()) TextButton(onClick = {
                        scope.launch {
                            try {
                                vm.catalog.clear()
                                indexed = emptyList()
                                vm.showToast("已清空在线索引，不影响当前列表、收藏和历史")
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { vm.showToast("清空索引失败") }
                        }
                    }) { Text("清空在线索引 · "+indexed.size+" 条") }
                    if (privateMode) Text("无痕模式 · 不记录本次搜索", color = Accent)
                }
                if (!privateMode && library.recent.isNotEmpty()) {
                    item { ActionRow(Icons.Rounded.History, "最近搜索", detail = "清空") { store.update { it.copy(recent = emptyList()) } } }
                    items(library.recent) { term -> ActionRow(Icons.Rounded.Search, term) { query = term } }
                }
            }
        } else if (searching || reading || vm.localLoading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (hits.isEmpty() && albums.isEmpty() && authors.isEmpty()) {
            EmptyPanel(Icons.Rounded.SearchOff, "未找到结果", "仅搜索本机已索引或可用的内容。试试其他关键词或分类。")
        } else key(tab, query) {
            val playlist = remember(hits) { hits.map { it.video } }
            LazyColumn(contentPadding = gridPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(albums) { album -> ActionRow(Icons.Rounded.Bookmark, album.name, Accent, "${album.videos.size} 个") {
                    save(); openAlbum(album.id)
                } }
                items(authors) { author -> ActionRow(Icons.Rounded.Person, "@${author.displayHandle}", detail = author.note) {
                    save(); query = author.handle; tab = SearchScope.AUTHOR
                } }
                item { Text("${hits.size} 个视频 · 仅本机索引", color = TextSecondary, style = MaterialTheme.typography.bodySmall) }
                items(hits, key = { it.video.likeKey }) { hit ->
                    val video = hit.video
                    Row(Modifier.fillMaxWidth().clip(posterShape).background(Surface).clickable {
                        save(); play(video, playlist)
                    }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        VideoPoster(video.poster.ifBlank { vm.localThumbOverrides[video.src].orEmpty() }, Modifier.size(58.dp, 78.dp).clip(posterShape))
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(highlight(video.title.ifBlank { video.id }, words), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val detail = listOf(video.source.label, video.tweetAccount.takeIf { it.isNotBlank() }?.let { "@$it" }.orEmpty(),
                                hit.albums.joinToString(" / "), hit.file, video.id, video.urlCd).filter { it.isNotBlank() }.distinct()
                            Text(highlight(detail.joinToString(" · "), words), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = TextTertiary)
                        }
                        ToolButton(Icons.Rounded.BookmarkBorder, "收藏到合集") { vm.collecting = video }
                    }
                }
            }
        }
    }
}
