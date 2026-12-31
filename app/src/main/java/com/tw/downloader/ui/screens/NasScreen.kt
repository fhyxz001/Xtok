package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.tw.downloader.data.nas.*
import com.tw.downloader.data.repository.searchTerms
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
import com.tw.downloader.data.model.ResumePolicy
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
    active: Boolean,
    privateQuery: String,
    onPrivateQuery: (String) -> Unit,
    likes: VideoLikes,
    history: PlaybackHistory,
    resumePolicy: ResumePolicy,
    onAddConnection: () -> Unit,
    onEditConnection: (NasConnection) -> Unit,
    onSave: (() -> Unit) -> Unit,
    onPublished: () -> Unit,
    onPlay: (List<VideoEntry>, Int, Boolean) -> Unit,
    onShortFeed: (NasConnection, List<NasFeedItem>, Int) -> Unit,
) {
    val connection = vm.connection
    val path = vm.currentPath
    var searching by rememberSaveable(connection?.id, path) { mutableStateOf(false) }
    var savedQuery by rememberSaveable(connection?.id, path, history.incognito) { mutableStateOf("") }
    val query = if (history.incognito) privateQuery else savedQuery
    fun updateQuery(text: String) { if (history.incognito) onPrivateQuery(text) else savedQuery = text }
    val media = vm.media
    val index = media[connection]
    var tab by rememberSaveable(connection?.id) { mutableIntStateOf(0) }
    var tools by remember(connection) { mutableStateOf(false) }
    var locations by remember(connection) { mutableStateOf(false) }
    var more by remember(connection, tab, path) { mutableStateOf<NasEntry?>(null) }
    var removing by remember(connection) { mutableStateOf(emptyList<NasEntry>()) }
    var selectedRoots by rememberSaveable(connection?.id, index.roots) { mutableStateOf(emptyList<String>()) }
    val grid = key(connection?.id, path, tab) { rememberLazyGridState() }
    val source = when (tab) {
        1 -> index.videos
        2 -> index.offline.values.toList()
        else -> vm.entries
    }
    val matches = remember(source, query, selectedRoots, tab) {
        val words = searchTerms(query)
        source.filter { entry ->
            (tab != 1 || selectedRoots.isEmpty() || selectedRoots.any { under(entry.path, it) }) &&
                words.all { entry.name.contains(it, true) || entry.path.contains(it, true) }
        }
    }
    var selected by remember(connection, path, matches, tab) { mutableStateOf(emptySet<NasEntry>()) }
    fun toggle(entry: NasEntry) { selected = if (entry in selected) selected - entry else selected + entry }
    val hint = listOf("搜索 NAS 当前目录 · 文件名或标题", "搜索 NAS 全部目录 · 文件名或路径", "搜索 NAS 离线视频")[tab]
    val folders = remember(matches) { matches.filter { it.isDirectory } }
    val videos = remember(matches) { matches.filter { !it.isDirectory && isVideoFileName(it.name) } }
    val images = remember(matches) { matches.filter { !it.isDirectory && isImageFileName(it.name) } }
    val supportsShortMode = connection != null && (connection.protocol == NasProtocol.WEBDAV || connection.protocol == NasProtocol.OPENLIST)
    val feedItems = remember(videos, images, path) {
        buildList {
            if (images.isNotEmpty()) {
                val albumTitle = path.substringAfterLast('/').ifEmpty { "图片合集" }
                add(NasFeedItem.ImageAlbum(albumTitle, images))
            }
            videos.forEach { add(NasFeedItem.Video(it)) }
        }
    }
    fun openShortFeed() { connection?.let { onShortFeed(it, feedItems, 0) } }
    fun closeSearch() { searching = false; updateQuery("") }
    LaunchedEffect(Unit) { vm.ensureLoaded() }
    BackHandler(active && (searching || selected.isNotEmpty() || (tab == 0 && path.isNotEmpty()))) {
        when { selected.isNotEmpty() -> selected = emptySet(); searching -> closeSearch(); else -> vm.goUp() }
    }

    TabPage {
        if (vm.readingConfig || vm.configError) {
            PageHeader("NAS 文件")
            if (vm.configError) EmptyPanel(Icons.Rounded.Lock, "无法安全读取 NAS 配置",
                "原配置已保留，请解锁设备后重试。", "重试", vm::loadConnections)
            else GridLoading()
            return@TabPage
        }
        if (searching) SearchHeader(query, hint, ::updateQuery, ::closeSearch)
        else PageHeader("NAS 文件", connection?.name.orEmpty()) {
            if (connection != null) {
                ToolButton(AppIcons.Search, hint) { searching = true }
                ToolButton(AppIcons.Settings, "编辑连接") { onEditConnection(connection) }
            }
            ToolButton(AppIcons.Add, "添加连接", Accent, action = onAddConnection)
        }
        val inactive = media.inactiveCount(vm.connections)
        var clearInactive by remember { mutableStateOf(false) }
        if (inactive > 0 && !media.busy) {
            TextButton({ clearInactive = true }) { Text("清理已删除或变更连接的 $inactive 个离线副本") }
            if (clearInactive) AlertDialog(onDismissRequest = { clearInactive = false },
                title = { Text("清理失联离线副本？") }, text = { Text("这些副本无法通过当前连接访问。清理不会删除 NAS 原件。") },
                confirmButton = { TextButton({ clearInactive = false; media.clearInactive(vm.connections) }) { Text("清理", color = Error) } },
                dismissButton = { TextButton({ clearInactive = false }) { Text("取消") } })
        }
        if (connection == null) {
            EmptyPanel(Icons.Rounded.Dns, "连接你的 NAS", "添加 WebDAV、OpenList 或 SMB 共享目录，直接播放网络中的视频。", "添加连接", onAddConnection)
            return@TabPage
        }
        if (vm.connections.size > 1 && !searching) {
            FilterTabs(vm.connections.map { it.name }, vm.connections.indexOf(connection)) { vm.selectConnection(vm.connections[it].id) }
        }
        if (removing.isNotEmpty()) AlertDialog(onDismissRequest = { removing = emptyList() },
            title = { Text("移除 ${removing.size} 个离线副本？") },
            text = { Text("仅释放应用内的离线空间，不会删除 NAS 或已保存到手机的视频。") },
            confirmButton = { TextButton({ media.removeOffline(connection, removing); removing = emptyList() }) { Text("移除", color = Error) } },
            dismissButton = { TextButton({ removing = emptyList() }) { Text("取消") } })
        fun saveVideos(batch: List<NasEntry>) {
            onSave { media.download(connection, batch, false, onPublished) }
        }
        more?.let { entry ->
            val cached = entry.cacheKey(connection) in index.offline
            val batch = listOf(entry)
            ActionSheet(entry.name, { more = null }) {
                Text("/${entry.path} · ${FormatUtils.fmtFileSize(entry.size)}", color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp))
                if (media.ready && !media.busy) {
                    ActionRow(Icons.Rounded.OfflinePin, if (cached) "移除离线副本" else "离线缓存",
                        detail = if (cached) "不删除 NAS 原件" else "仅在应用内播放") {
                        more = null
                        if (cached) removing = batch else media.download(connection, batch, true, vm::invalidateThumbnails)
                    }
                    ActionRow(AppIcons.Download, "保存到手机", detail = "可用其他应用打开") { more = null; saveVideos(batch) }
                }
                ActionRow(AppIcons.Select, "批量选择") { more = null; toggle(entry) }
            }
        }
        if (locations) ActionSheet("${connection.name} · 快捷目录", { locations = false }) {
            fun openFolder(folder: String) {
                locations = false
                closeSearch()
                tab = 0
                vm.enterDirectory(folder)
            }
            ActionRow(Icons.Rounded.Home, "根目录") { openFolder("") }
            if (path.isNotEmpty()) {
                val pinned = path in vm.pins
                ActionRow(if (pinned) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    if (pinned) "从常用移除当前目录" else "添加当前目录到常用", ActionInk, path.substringAfterLast('/')) {
                    vm.togglePin(path)
                }
            }
            if (vm.pins.isEmpty()) {
                Text("进入文件夹后可将它添加到常用目录。", color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
            }
            vm.pins.sorted().forEach { folder ->
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ActionRow(Icons.Rounded.Folder, "/$folder", if (folder == path) ActionInk else TextPrimary) { openFolder(folder) }
                    }
                    ToolButton(Icons.Rounded.Star, "移除常用目录 /$folder", TextPrimary) { vm.togglePin(folder) }
                }
            }
            if (!history.incognito) vm.recent.filter { it.isNotBlank() && it != path && it !in vm.pins }.forEach { folder ->
                ActionRow(AppIcons.History, "/$folder", detail = "最近访问") { openFolder(folder) }
            }
        }
        val archive = media.archive
        var confirm by remember(connection, path) { mutableStateOf(false) }
        var destination by rememberSaveable { mutableStateOf<String?>(null) }
        var recipient by rememberSaveable { mutableStateOf<String?>(null) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
            val folder = destination
            if (files.isNotEmpty() && folder != null && recipient == connection.sourceKey()) {
                media.upload(connection, folder, files) { if (connection == vm.connection) vm.refresh() }
            }
            destination = null
        }
        val here = ArchiveTarget(connection.sourceKey(), path)
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("设置自动归档？") },
            text = { Text("将此后完成的在线下载复制到 ${connection.name}/$path，校验后保留手机原件，不覆盖同名文件。更换目录将取消旧的待归档任务。") },
            confirmButton = { TextButton({ archive.configure(here); confirm = false }) { Text("启用") } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
        fun scan() { if (index.roots.isNotEmpty()) media.scan(connection, index.roots) }
        if (tools) ActionSheet(if (tab == 0) "目录 /$path" else "媒体库管理", { tools = false }) {
            if (tab == 0) {
                ActionRow(Icons.Rounded.CreateNewFolder, "加入媒体库", detail = "含子目录") {
                    tools = false; media.scan(connection, index.roots + path); tab = 1; selectedRoots = emptyList()
                }
                if (connection.supportsUpload) {
                    ActionRow(Icons.Rounded.Upload, "上传手机视频", detail = "可多选 · 不覆盖") {
                        tools = false; destination = path; recipient = connection.sourceKey(); picker.launch(arrayOf("video/*"))
                    }
                    if (archive.target != here) ActionRow(Icons.Rounded.CloudUpload, "自动归档至此目录") {
                        tools = false
                        if (connection.needsPassword || (!connection.rememberPassword && connection.password.isNotEmpty())) {
                            media.result = "请先在连接设置中保存密码，以便后台归档"
                        } else confirm = true
                    }
                }
            }
            if (archive.target != null) {
                val target = archive.target!!
                val server = vm.connections.find { it.sourceKey() == target.source }?.name.orEmpty()
                ActionRow(Icons.Rounded.CloudOff, "关闭归档并取消待传", detail = "$server/${target.directory}") {
                    archive.configure(null); tools = false
                }
                if (archive.pending.isNotEmpty()) ActionRow(AppIcons.Refresh, "重试归档", detail = "${archive.pending.size} 个") {
                    archive.retry(); tools = false
                }
            }
            if (index.roots.isNotEmpty()) ActionRow(AppIcons.Refresh, "重新扫描全部索引", detail = "${index.roots.size} 个目录") {
                scan(); tools = false
            }
            index.roots.forEach { root ->
                ActionRow(Icons.Rounded.RemoveCircleOutline, "移除索引 /$root", detail = "保留文件") {
                    media.removeRoot(connection, root); tools = false
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                SectionTabs(listOf("文件", "媒体库 ${index.videos.size}", "离线 ${index.offline.size}"), tab) { tab = it; closeSearch() }
            }
            if (supportsShortMode && feedItems.isNotEmpty()) {
                ToolButton(Icons.Rounded.Slideshow, "短视频模式（支持图片合集）", Accent) {
                    openShortFeed()
                }
            }
            ToolButton(Icons.Rounded.Shuffle, "随机播放 · 本轮不重复", enabled = videos.isNotEmpty()) {
                onPlay(videos.mapNotNull(vm::videoEntry), 0, true)
            }
            ToolButton(AppIcons.More, "索引、上传与归档", Accent, enabled = media.ready && !media.busy) { tools = true }
        }
        if (media.busy || media.result.isNotEmpty() || archive.active || archive.message.isNotEmpty()) {
            val status = media.progress.ifEmpty { media.result }.ifEmpty { if (archive.active) "自动归档中…" else archive.message }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(status, style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.weight(1f))
                if (media.busy || !archive.active || media.result.isNotEmpty()) TextButton({ if (media.busy) media.cancel() else { media.result = ""; archive.dismiss() } }) {
                    Text(if (media.busy) "停止" else "知道了")
                }
            }
        }
        if (selected.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                val batch = selected.toList()
                TextButton({ selected = emptySet() }) { Text("取消 ${batch.size}") }
                TextButton({ selected = videos.toSet() }) { Text("全选") }
                TextButton({
                    selected = emptySet()
                    if (tab == 2) removing = batch
                    else media.download(connection, batch, true) { vm.invalidateThumbnails() }
                }, enabled = !media.busy) { Text(if (tab == 2) "移除离线副本" else "离线缓存") }
                TextButton({
                    selected = emptySet()
                    saveVideos(batch)
                }, enabled = !media.busy) { Text("保存到手机") }
            }
        } else if (tab == 1 && index.roots.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChipPill("全部", selectedRoots.isEmpty()) { selectedRoots = emptyList() }
                index.roots.forEach { root ->
                    FilterChipPill("/$root", root in selectedRoots) {
                        selectedRoots = if (root in selectedRoots) selectedRoots - root else selectedRoots + root
                    }
                }
            }
        } else if (tab == 0) {
            val scroll = rememberScrollState()
            val crumbs = remember(path) { path.split('/').filter { it.isNotEmpty() } }
            LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
            Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { locations = true }) {
                    Icon(if (path in vm.pins) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, modifier = Modifier.size(18.dp))
                    Text(" 常用")
                }
                Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
                    (listOf("根目录") + crumbs).forEachIndexed { index, text ->
                        if (index > 0) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null,
                            tint = TextTertiary, modifier = Modifier.size(16.dp))
                        val current = index == crumbs.size
                        Text(text, color = if (current) TextPrimary else ActionInk, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.clickable(enabled = !current) { vm.enterDirectory(crumbs.take(index).joinToString("/")) }
                                .padding(horizontal = 6.dp, vertical = 12.dp))
                    }
                }
            }
        }
        if (tab == 0 && !searching && selected.isEmpty() && !history.incognito) {
            val key = remember(connection) { connection.sourceKey() }
            val last = history.records.firstOrNull { record ->
                record.video.isNas && record.video.nasSourceKey == key && record.resumePosition(resumePolicy) > 0
            }
            if (last != null && vm.canPlay(last.video)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter).clip(posterShape).background(Surface)
                    .clickable(onClickLabel = "继续观看") {
                        val playlist = videos.mapNotNull(vm::videoEntry)
                        val position = playlist.indexOfFirst { it.likeKey == last.video.likeKey }
                        if (position >= 0) onPlay(playlist, position, false)
                        else onPlay(listOf(last.video), 0, false)
                    }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Play, null, tint = Accent)
                    Text("继续观看 · ${last.video.title.ifBlank { last.video.nasPath.substringAfterLast('/') }}",
                        color = TextPrimary, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                    Text(FormatUtils.fmtDurationMs(last.resumeMs), color = ActionInk, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        val refresh = { if (tab == 0) vm.refresh() else if (tab == 1) scan() }
        when {
            tab == 0 && vm.loading && vm.entries.isEmpty() -> GridLoading()
            tab == 0 && vm.error.isNotEmpty() -> EmptyPanel(Icons.Rounded.CloudOff, "无法读取目录", vm.error, "重试", vm::refresh) {
                if (path.isNotBlank()) TextButton(onClick = { vm.enterDirectory("") }) { Text("返回根目录") }
                TextButton(onClick = { onEditConnection(connection) }) { Text("检查连接设置") }
            }
            videos.isEmpty() && folders.isEmpty() && images.isEmpty() && query.isNotBlank() ->
                EmptyPanel(Icons.Rounded.SearchOff, "没有匹配项", hint, "清空搜索", ::closeSearch)
            videos.isEmpty() && tab != 0 -> EmptyPanel(Icons.Rounded.VideoLibrary,
                if (tab == 1) "暂无索引视频" else "暂无离线视频",
                if (tab == 1) "在文件页进入目录，点右侧更多，选择加入媒体库。" else "长按视频可批量离线，断网后仍可播放。",
                "浏览文件", { tab = 0 })
            videos.isEmpty() && folders.isEmpty() && images.isEmpty() -> EmptyPanel(Icons.Rounded.FolderOpen, "目录为空", "这里没有可播放的视频、图片或子目录",
                if (path.isEmpty()) "刷新" else "返回上一级", { if (path.isEmpty()) vm.refresh() else vm.goUp() })
            else -> key(connection.id, path, query, tab, selectedRoots) {
                PullToRefreshBox(tab == 0 && vm.loading, refresh, modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(videoColumns(), state = grid, contentPadding = videoGridPadding, horizontalArrangement = videoGridGap,
                        verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
                        if (supportsShortMode && images.isNotEmpty()) {
                            item(key = "image_album_entry", span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface)
                                        .clickable { openShortFeed() }.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Rounded.Collections, null, tint = Accent, modifier = Modifier.size(26.dp))
                                    Text(
                                        "图片合集 · ${images.size} 张（左右滑动浏览）",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                                    )
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = TextTertiary)
                                }
                            }
                        }
                        items(folders, key = { it.path }, span = { GridItemSpan(maxLineSpan) }) { folder ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface)
                                .clickable { vm.enterDirectory(folder.path) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Folder, null, tint = TextSecondary, modifier = Modifier.size(26.dp))
                                Text(folder.name, style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = TextTertiary)
                            }
                        }
                        itemsIndexed(videos, key = { _, entry -> vm.thumbKey(entry) }) { index, entry ->
                            val thumbKey = remember(connection, entry) { vm.thumbKey(entry) }
                            val video = remember(connection, entry, vm.thumbPaths[thumbKey], vm.durationsMs[thumbKey]) {
                                vm.videoEntry(entry)
                            } ?: return@itemsIndexed
                            LaunchedEffect(vm.loadGeneration, thumbKey, thumbKey in vm.media[connection].offline) { vm.ensureThumb(entry) }
                            VideoCard(video, likes.isLiked(video), { likes.toggle(video) }, {
                                val playlist = videos.mapNotNull(vm::videoEntry)
                                if (playlist.getOrNull(index)?.id == video.id) onPlay(playlist, index, false)
                            }, onMore = { more = entry }, selecting = selected.isNotEmpty(), checked = entry in selected,
                                onSelect = { toggle(entry) }, badge = if (thumbKey in vm.media[connection].offline) "已离线" else "",
                                subtitle = if (tab == 0) FormatUtils.fmtFileSize(entry.size) else "/${entry.path.substringBeforeLast('/', "")}", progress = history.find(video)?.progress ?: 0f,
                                modifier = Modifier.animateItem())
                        }
                    }
                }
            }
        }
    }
}
