package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.isVideoFileName
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.PlaybackHistory
import com.tw.downloader.viewmodel.VideoLikes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NasScreen(
    vm: NasViewModel,
    likes: VideoLikes,
    history: PlaybackHistory,
    onAddConnection: () -> Unit,
    onEditConnection: (NasConnection) -> Unit,
    onPlay: (List<VideoEntry>, Int, String) -> Unit,
) {
    val connection = vm.connection
    val path = vm.currentPath
    var searching by rememberSaveable(connection?.id, path) { mutableStateOf(false) }
    var query by rememberSaveable(connection?.id, path) { mutableStateOf("") }
    val matches = remember(vm.entries, query) { vm.entries.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    val folders = remember(matches) { matches.filter { it.isDirectory } }
    val videos = remember(matches) { matches.filter { !it.isDirectory && isVideoFileName(it.name) } }
    fun closeSearch() { searching = false; query = "" }
    LaunchedEffect(Unit) { vm.ensureLoaded() }
    BackHandler(searching || path.isNotEmpty()) { if (searching) closeSearch() else vm.goUp() }

    TabPage {
        if (searching) SearchHeader(query, "搜索当前目录", { query = it }, ::closeSearch)
        else PageHeader("NAS", connection?.name.orEmpty()) {
            if (connection != null) {
                ToolButton(Icons.Rounded.Search, "搜索当前目录") { searching = true }
                ToolButton(Icons.Rounded.Settings, "编辑连接") { onEditConnection(connection) }
            }
            ToolButton(Icons.Rounded.Add, "添加连接", Accent, action = onAddConnection)
        }
        if (connection == null) {
            EmptyPanel(Icons.Rounded.Dns, "连接你的 NAS", "添加 WebDAV 或 SMB 共享目录，直接播放网络中的视频。", "添加连接", onAddConnection)
            return@TabPage
        }
        if (vm.connections.size > 1 && !searching) {
            SectionTabs(vm.connections.map { it.name }, vm.connections.indexOf(connection)) { vm.selectConnection(vm.connections[it].id) }
        }
        val scroll = rememberScrollState()
        val crumbs = remember(path) { path.split('/').filter { it.isNotEmpty() } }
        LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            (listOf("根目录") + crumbs).forEachIndexed { index, text ->
                if (index > 0) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = TextTertiary, modifier = Modifier.size(16.dp))
                val current = index == crumbs.size
                Text(text, color = if (current) TextPrimary else Accent, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.clickable(enabled = !current) { vm.enterDirectory(crumbs.take(index).joinToString("/")) }
                        .padding(horizontal = 6.dp, vertical = 12.dp))
            }
        }
        when {
            vm.loading && vm.entries.isEmpty() -> GridLoading()
            vm.error.isNotEmpty() -> EmptyPanel(Icons.Rounded.CloudOff, "无法读取目录", vm.error, "重试", vm::refresh) {
                TextButton(onClick = { onEditConnection(connection) }) { Text("检查连接设置") }
            }
            videos.isEmpty() && folders.isEmpty() && query.isNotBlank() ->
                EmptyPanel(Icons.Rounded.SearchOff, "没有匹配项", "只在当前目录搜索文件和文件夹", "清空搜索", ::closeSearch)
            videos.isEmpty() && folders.isEmpty() -> EmptyPanel(Icons.Rounded.FolderOpen, "目录为空", "这里没有可播放的视频或子目录",
                if (path.isEmpty()) "刷新" else "返回上一级", { if (path.isEmpty()) vm.refresh() else vm.goUp() })
            else -> key(connection.id, path, query) {
                PullToRefreshBox(vm.loading, vm::refresh, modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(videoColumns(), contentPadding = gridPadding, horizontalArrangement = gridGap,
                        verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
                        items(folders, key = { it.path }, span = { GridItemSpan(maxLineSpan) }) { folder ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface)
                                .clickable { vm.enterDirectory(folder.path) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Folder, null, tint = Amber, modifier = Modifier.size(26.dp))
                                Text(folder.name, style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = TextTertiary)
                            }
                        }
                        itemsIndexed(videos, key = { _, entry -> entry.path }) { index, entry ->
                            val thumbKey = remember(connection, entry) { vm.thumbKey(entry) }
                            val video = remember(connection, entry, vm.thumbPaths[thumbKey], vm.durationsMs[thumbKey]) {
                                vm.videoEntry(entry)
                            } ?: return@itemsIndexed
                            LaunchedEffect(vm.loadGeneration, thumbKey) { vm.ensureThumb(entry) }
                            VideoCard(video, likes.isLiked(video), { likes.toggle(video) }, {
                                val playlist = videos.mapNotNull(vm::videoEntry)
                                if (playlist.getOrNull(index)?.id == video.id) onPlay(playlist, index, connection.id)
                            }, subtitle = FormatUtils.fmtFileSize(entry.size), progress = history.find(video)?.progress ?: 0f)
                        }
                    }
                }
            }
        }
    }
}
