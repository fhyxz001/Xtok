package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.WaterfallViewModel

@Composable
internal fun SaveActions(vm: WaterfallViewModel, video: VideoEntry, close: () -> Unit) {
    val library = vm.library.state
    val count = library.albums.count { video in it && it.id != LATER }
    val later = library[LATER]?.contains(video) == true
    ActionRow(if (count > 0) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, "收藏到合集",
        detail = if (count > 0) "已加入 $count 个" else "") { vm.collecting = video; close() }
    ActionRow(Icons.Rounded.WatchLater, if (later) "移出稍后再看" else "稍后再看") {
        vm.library.toggle(LATER, video)
        close()
    }
}

@Composable
internal fun CollectionPicker(vm: WaterfallViewModel, video: VideoEntry) {
    var creating by remember { mutableStateOf(false) }
    val close = { vm.collecting = null }
    ActionSheet("收藏到 · 可多选", close) {
        vm.library.state.albums.forEach { album ->
            val added = video in album
            ActionRow(if (added) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, album.name,
                if (added) Accent else TextPrimary, "${album.videos.size} 个") { vm.library.toggle(album.id, video) }
        }
        ActionRow(Icons.Rounded.Add, "新建合集并加入", Accent) { creating = true }
        TextButton(onClick = close, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("完成") }
    }
    if (creating) AlbumName(vm.library, video = video) { creating = false }
}

@Composable
private fun AlbumName(store: LibraryStore, album: Album? = null, video: VideoEntry? = null, close: () -> Unit) {
    var text by remember { mutableStateOf(album?.name.orEmpty()) }
    val duplicate = store.state.albums.any { it.id != album?.id && it.name.equals(text.trim(), true) }
    AlertDialog(onDismissRequest = close, title = { Text(if (album == null) "新建合集" else "重命名合集") },
        text = { OutlinedTextField(text, { text = it.take(40) }, label = { Text(if (duplicate) "名称已存在" else "合集名称") },
            singleLine = true, isError = duplicate) },
        confirmButton = { TextButton(enabled = text.isNotBlank() && !duplicate, onClick = {
            store.update { it.name(album?.id, text, video) }; close()
        }) { Text("保存") } }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
internal fun LibraryScreen(vm: WaterfallViewModel, nas: NasViewModel, initial: String?, back: () -> Unit,
                           play: (VideoEntry, List<VideoEntry>, Boolean) -> Unit) {
    val store = vm.library
    var selected by rememberSaveable { mutableStateOf(initial) }
    var creating by remember { mutableStateOf(false) }
    val album = selected?.let { store.state[it] }
    LaunchedEffect(Unit) { vm.loadLocalVideos() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (album == null) {
            SubpageHeader("我的收藏", back)
            LazyVerticalGrid(GridCells.Adaptive(145.dp), contentPadding = gridPadding,
                horizontalArrangement = gridGap, verticalArrangement = gridGap) {
                items(store.state.albums, key = { it.id }) { group ->
                    Column(Modifier.clip(posterShape).background(Surface).clickable { selected = group.id }) {
                        Box(Modifier.fillMaxWidth().height(108.dp), contentAlignment = Alignment.Center) {
                            val cover = group.cover
                            val poster = cover?.poster.orEmpty().ifBlank { vm.localThumbOverrides[cover?.src].orEmpty() }
                            if (poster.isNotEmpty()) VideoPoster(poster, Modifier.fillMaxSize())
                            else Icon(when (group.id) {
                                LATER -> Icons.Rounded.WatchLater
                                FAVORITES -> Icons.Rounded.Bookmark
                                else -> Icons.Rounded.VideoLibrary
                            }, null, tint = Accent, modifier = Modifier.size(36.dp))
                        }
                        Text(group.name, Modifier.padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${group.videos.size} 个视频", Modifier.padding(12.dp, 6.dp, 12.dp, 14.dp), color = TextTertiary,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                item { OutlinedButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().height(108.dp),
                    shape = posterShape) { Text("＋ 新建合集") } }
            }
        } else key(album.id) {
            val exit = { if (initial != null) back() else selected = null }
            BackHandler { exit() }
            AlbumContents(vm, nas, album, exit, play)
        }
    }
    if (creating) AlbumName(store) { creating = false }
}

@Composable
private fun AlbumContents(vm: WaterfallViewModel, nas: NasViewModel, album: Album, back: () -> Unit,
                          play: (VideoEntry, List<VideoEntry>, Boolean) -> Unit) {
    val store = vm.library
    val local = remember(vm.localItems) { vm.localItems.mapTo(hashSetOf()) { it.uri } }
    val available by remember(album, local, nas) { derivedStateOf {
        album.videos.filter { (!it.isLocal || it.src in local) && nas.canPlay(it) }
    } }
    val availableKeys = remember(available) { available.mapTo(hashSetOf()) { it.likeKey } }
    var options by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var rowMenu by remember { mutableStateOf<VideoEntry?>(null) }
    fun finish() { choosing = false; moving = false; selected = emptySet() }
    fun toggle(key: String) { selected = if (key in selected) selected - key else selected + key }
    fun move(to: String?) {
        val keys = selected
        store.update { it.transfer(album.id, keys, to) }
        finish()
    }
    BackHandler(choosing) { finish() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SubpageHeader(album.name, if (choosing) ::finish else back) }
        ToolButton(Icons.Rounded.Shuffle, "随机播放", Accent, enabled = available.isNotEmpty()) {
            val shuffled = available.shuffled()
            play(shuffled.first(), shuffled, true)
        }
        ToolButton(Icons.Rounded.MoreHoriz, "合集选项") { options = true }
    }
    if (choosing) Row(Modifier.padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
        Text("已选 ${selected.size}", Modifier.weight(1f))
        TextButton(onClick = { selected = if (selected.size == album.videos.size) emptySet() else album.videos.map { it.likeKey }.toSet() }) { Text("全选") }
        TextButton(onClick = { moving = true }, enabled = selected.isNotEmpty()) { Text("移动") }
        TextButton(onClick = { move(null) }, enabled = selected.isNotEmpty()) { Text("移除", color = Error) }
    } else if (album.videos.isNotEmpty()) Text("${album.videos.size} 个视频 · 长按右侧手柄拖动排序",
        Modifier.padding(pageGutter, 6.dp), color = TextTertiary, style = MaterialTheme.typography.bodySmall)
    if (album.videos.isEmpty()) EmptyPanel(Icons.Rounded.BookmarkBorder, "这里还没有视频", "在视频的更多菜单里选择收藏或稍后再看。")
    val rowHeight = 90.dp
    val current by rememberUpdatedState(album)
    var dragging by remember { mutableStateOf<String?>(null) }
    LazyColumn(contentPadding = gridPadding) {
        itemsIndexed(album.videos, key = { _, video -> video.likeKey }) { _, video ->
            val key = video.likeKey
            val valid = key in availableKeys
            val missing = key in store.state.unavailable
            Row(Modifier.fillMaxWidth().height(rowHeight).clip(posterShape)
                .background(if (dragging == key) SurfaceVariant else Background).clickable {
                    if (choosing) toggle(key) else if (valid) play(video, available, false) else vm.showToast("请检查原文件或 NAS 连接")
                }, verticalAlignment = Alignment.CenterVertically) {
                if (choosing) Checkbox(key in selected, { toggle(key) })
                VideoPoster(video.poster.ifBlank { vm.localThumbOverrides[video.src].orEmpty() }, Modifier.size(56.dp, 74.dp).clip(posterShape))
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(video.title.ifBlank { video.id }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(when {
                        valid && missing -> "上次播放时文件不存在 · 点击重试"
                        valid -> video.source.label
                        vm.localLoading || nas.readingConfig -> "正在检查…"
                        else -> "文件或连接不可用"
                    }, style = MaterialTheme.typography.bodySmall, color = if (valid && !missing) TextTertiary else Amber)
                }
                if (!choosing) {
                    ToolButton(Icons.Rounded.MoreHoriz, "视频选项") { rowMenu = video }
                    Box(Modifier.size(44.dp).pointerInput(key) {
                        var distance = 0f
                        var position = 0
                        detectDragGesturesAfterLongPress(onDragStart = {
                            dragging = key; distance = 0f; position = current.videos.indexOfFirst { it.likeKey == key }
                        }, onDragEnd = { dragging = null }, onDragCancel = { dragging = null }) { event, delta ->
                            event.consume()
                            distance += delta.y
                            val diff = (distance / rowHeight.toPx()).toInt()
                            val target = (position + diff).coerceIn(current.videos.indices)
                            if (target != position) {
                                distance -= (target - position) * rowHeight.toPx()
                                position = target
                                store.update { it.edit(album.id) { group -> group.move(key, target) } }
                            }
                        }
                    }, contentAlignment = Alignment.Center) { Icon(Icons.Rounded.DragHandle, "拖动排序", tint = TextTertiary) }
                }
            }
        }
    }
    if (options) ActionSheet(album.name, { options = false }) {
        ActionRow(Icons.Rounded.Checklist, "批量管理") { options = false; choosing = true }
        ActionRow(Icons.Rounded.Download, "下载合集中的在线视频") { options = false; vm.downloadVideos(album.videos) }
        if (!album.builtIn) {
            ActionRow(Icons.Rounded.Edit, "重命名") { options = false; rename = true }
            ActionRow(Icons.Rounded.DeleteOutline, "删除合集", Error) { options = false; delete = true }
        }
    }
    rowMenu?.let { video ->
        ActionSheet(video.title.ifBlank { video.id }, { rowMenu = null }) {
            SaveActions(vm, video) { rowMenu = null }
            ActionRow(Icons.Rounded.Image, "设为合集封面") {
                store.update { it.edit(album.id) { group -> group.copy(coverKey = video.likeKey) } }; rowMenu = null
            }
            ActionRow(Icons.Rounded.VerticalAlignTop, "移到最前") {
                store.update { it.edit(album.id) { group -> group.move(video.likeKey, 0) } }; rowMenu = null
            }
            ActionRow(Icons.Rounded.RemoveCircleOutline, "从此合集移除", Error) {
                store.update { it.transfer(album.id, setOf(video.likeKey), null) }; rowMenu = null
            }
        }
    }
    if (moving) ActionSheet("移动到", { moving = false }) {
        store.state.albums.filterNot { it.id == album.id }.forEach { target ->
            ActionRow(Icons.Rounded.Folder, target.name) { move(target.id) }
        }
    }
    if (rename) AlbumName(store, album) { rename = false }
    if (delete) AlertDialog(onDismissRequest = { delete = false }, title = { Text("删除「${album.name}」？") },
        text = { Text("不删除视频文件，也不影响其他合集。") },
        confirmButton = { TextButton(onClick = { store.update { it.delete(album.id) }; back() }) { Text("删除", color = Error) } },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("取消") } })
}
