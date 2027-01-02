package com.tw.downloader.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.tw.downloader.data.model.*
import com.tw.downloader.data.repository.folderName
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import com.tw.downloader.viewmodel.LocalFilter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalVideosScreen(vm: WaterfallViewModel,
                      onNas: () -> Unit, onDuplicates: () -> Unit, onPushToNas: (List<LocalMediaItem>) -> Unit,
                      onNavigateToPlayer: (List<LocalMediaItem>, Int) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val grid = rememberLazyGridState()
    val swipe = rememberTabSwipe()
    val items = vm.visibleLocalItems
    val totalSize = remember(items) { FormatUtils.fmtFileSize(items.sumOf { it.sizeBytes.coerceAtLeast(0L) }) }
    val summary = "${items.size} 个" + if (totalSize.isBlank()) "" else " · $totalSize"
    val selecting = vm.localSelectMode
    val selectedItems = if (selecting) items.filter { it.uri in vm.localSelectedUris } else emptyList()
    var searching by rememberSaveable { mutableStateOf(vm.localSearchQuery.isNotBlank()) }
    var folders by remember { mutableStateOf(false) }
    SheetHost(folders.takeIf { it }) { FolderSheet(vm, downloadSettings = false) { folders = false } }
    var sorting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<LocalMediaItem?>(null) }
    var replaceId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletion by remember { mutableStateOf(emptyList<LocalMediaItem>()) }
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    fun granted() = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    var hasAccess by remember { mutableStateOf(granted()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val requestAccess = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasAccess = it
        denied = !it
        vm.loadLocalVideos()
    }
    fun accessVideos() {
        when {
            hasAccess -> vm.loadLocalVideos()
            denied -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            else -> requestAccess.launch(permission)
        }
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val id = replaceId
        replaceId = null
        if (uri != null && id != null) vm.replaceLocalCover(id, uri)
    }
    LaunchedEffect(Unit) { vm.loadLocalVideos() }
    LifecycleResumeEffect(Unit) {
        if (hasAccess != granted()) { hasAccess = granted(); vm.loadLocalVideos() }
        onPauseOrDispose { }
    }
    val key = "${vm.localFolder}:${vm.localSearchQuery}:${vm.localSort}:${vm.localFilter}"
    var previous by remember { mutableStateOf(key) }
    LaunchedEffect(key) {
        if (key != previous) grid.scrollToItem(0)
        previous = key
    }
    LaunchedEffect(grid.isScrollInProgress) { if (grid.isScrollInProgress) focus.clearFocus() }
    fun closeSearch() { searching = false; vm.updateLocalSearch("") }
    BackHandler(selecting || searching || vm.localFilter != LocalFilter.ALL) {
        when {
            selecting -> vm.clearLocalSelection()
            searching -> closeSearch()
            else -> vm.filterLocal(LocalFilter.ALL)
        }
    }

    if (deletion.isNotEmpty()) {
        val description = deletion.singleOrNull()?.let { "「${it.title.ifBlank { it.displayName }.take(40)}」" }
            ?: "选中的 ${deletion.size} 个视频"
        AlertDialog(onDismissRequest = { deletion = emptyList() }, title = { Text("删除本地视频？") },
            text = { Text("将从设备删除$description，此操作无法撤销。", color = TextSecondary) },
            confirmButton = { TextButton(onClick = { vm.deleteLocalItems(deletion); deletion = emptyList() }) { Text("删除", color = Error) } },
            dismissButton = { TextButton(onClick = { deletion = emptyList() }) { Text("取消") } })
    }
    SheetHost(sorting.takeIf { it }) {
        ActionSheet("排序方式", { sorting = false }) {
            LocalSort.entries.forEach { order ->
                val selected = vm.localSort == order
                ActionRow(if (selected) Icons.Rounded.Check else AppIcons.Sort, order.label,
                    if (selected) ActionInk else TextPrimary) { vm.updateLocalSort(order); sorting = false }
            }
        }
    }
    SheetHost(menu) { item ->
        ActionSheet(item.displayName, { menu = null }) {
            ActionRow(Icons.Rounded.Image, "更换封面") {
                menu = null
                replaceId = item.id
                coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            ActionRow(Icons.Rounded.Folder, "查看所在文件夹", detail = folderName(item.folder)) {
                menu = null
                closeSearch()
                vm.filterLocal(LocalFilter.ALL)
                vm.filterFolder(item.folder)
            }
            ActionRow(AppIcons.Select, "批量选择") { menu = null; vm.toggleLocalSelect(item.uri) }
            if (FormatUtils.safeHttpUrl(item.tweetUrl) != null) ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "打开原帖") {
                openExternalUrl(context, item.tweetUrl); menu = null
            }
            if (FormatUtils.safeHttpUrl(item.authorUrl) != null) ActionRow(AppIcons.Profile, "作者主页") {
                openExternalUrl(context, item.authorUrl); menu = null
            }
            ActionRow(Icons.Rounded.DeleteOutline, "删除文件", Error) { menu = null; deletion = listOf(item) }
        }
    }
    Box(Modifier.fillMaxSize()) {
        TabPage {
            when {
                selecting -> PageHeader("选择视频", "共 ${items.size} 个") {
                    ToolButton(Icons.Rounded.DeleteOutline, if (vm.deleting) "删除中" else "删除选中视频", Error,
                        enabled = !vm.deleting && selectedItems.isNotEmpty()) { deletion = selectedItems }
                }
                searching -> SearchHeader(vm.localSearchQuery, "搜索本地视频：文件名、标题或 @作者", vm::updateLocalSearch, ::closeSearch)
                else -> PageHeader("本地", summary) {
                    ToolButton(AppIcons.Search, "搜索本地视频") { searching = true }
                    ToolButton(AppIcons.Sort, "排序：${vm.localSort.label}", if (vm.localSort == LocalSort.TIME_DESC) TextPrimary else Accent) { sorting = true }
                    ToolButton(AppIcons.Select, "多选", enabled = items.isNotEmpty()) { vm.toggleLocalSelectMode() }
                }
            }
            if (!selecting) {
                if (!searching) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val colors = ButtonDefaults.textButtonColors(contentColor = TextPrimary)
                        TextButton(onClick = { folders = true }, modifier = Modifier.weight(1f), colors = colors) {
                            Icon(Icons.Rounded.Folder, null, modifier = Modifier.size(19.dp))
                            Text("  " + (vm.localFolder?.let(::folderName) ?: "全部文件夹"), maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Icon(Icons.Rounded.ArrowDropDown, "选择文件夹")
                        }
                        TextButton(onClick = onNas, colors = colors) { Text("NAS 文件") }
                        TextButton(onClick = onDuplicates, colors = colors) { Text("查找重复") }
                    }
                }
                SectionTabs(LocalFilter.entries.map { it.label }, vm.localFilter.ordinal, swipe) { vm.filterLocal(LocalFilter.entries[it]) }
                if (vm.unavailableFolders.isNotEmpty()) TextButton(onClick = { folders = true }) { Text("有文件夹无法访问，请重新授权", color = Error) }
            }
            if (!hasAccess && !selecting && items.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter), verticalAlignment = Alignment.CenterVertically) {
                    Text("授权后可读取下载目录中的其他视频", style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.weight(1f))
                    TextButton(onClick = ::accessVideos) { Text(if (denied) "打开设置" else "授权") }
                }
            }
            PullToRefreshBox(vm.localLoading && items.isNotEmpty(), onRefresh = { if (!selecting) vm.loadLocalVideos() },
                modifier = Modifier.weight(1f).swipeTabs(swipe, vm.localFilter.ordinal, LocalFilter.entries.size, enabled = !selecting) {
                    vm.filterLocal(LocalFilter.entries[it])
                }) {
                when {
                    vm.localLoading && items.isEmpty() -> GridLoading()
                    items.isEmpty() && vm.localError.isBlank() && (vm.localSearchQuery.isNotBlank() ||
                        vm.localFilter != LocalFilter.ALL || vm.localFolder != null) -> EmptyPanel(
                        Icons.Rounded.SearchOff, "没有匹配的视频", when (vm.localFilter) {
                            LocalFilter.UNFINISHED -> "这里显示最近播放中还可续播的本地视频。"
                            LocalFilter.LIKED -> "点视频上的爱心后，可在这里找到喜欢的本地视频。"
                            LocalFilter.DOWNLOADED -> "本应用下载完成且仍可读取的视频会显示在这里。"
                            LocalFilter.RECENT -> "当前范围没有最近 7 天更新的文件。"
                            else -> "试试其他文件夹或关键词。"
                        }, "查看全部视频", {
                            closeSearch(); vm.filterFolder(null); vm.filterLocal(LocalFilter.ALL)
                        })
                    items.isEmpty() -> EmptyPanel(Icons.Rounded.VideoLibrary, if (vm.localError.isEmpty()) "还没有本地视频" else "无法读取视频",
                        vm.localError.ifBlank { "可添加已有视频的文件夹，或从发现页下载视频。" },
                        if (hasAccess) "重新扫描" else if (denied) "打开权限设置" else "授权读取视频", ::accessVideos)
                    else -> LazyVerticalGrid(videoColumns(), state = grid, contentPadding = videoGridPadding,
                        horizontalArrangement = videoGridGap, verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(items, key = { _, item -> item.uri }) { index, item ->
                            val cover = vm.localThumbOverrides[item.uri].orEmpty()
                            val video = remember(item, cover) { item.toVideoEntry(cover) }
                            VideoCard(video, vm.likes.isLiked(video), { vm.likes.toggle(video) }, { onNavigateToPlayer(items, index) },
                                subtitle = FormatUtils.fmtFileSize(item.sizeBytes), selecting = selecting,
                                checked = item.uri in vm.localSelectedUris, onSelect = { vm.toggleLocalSelect(item.uri) },
                                onMore = { menu = item }, coverVersion = item.coverVersion,
                                progress = vm.playbackHistory.find(video)?.progress ?: 0f,
                                modifier = Modifier.animateItem())
                        }
                    }
                }
            }
        }
        if (selecting) Box(Modifier.align(Alignment.BottomCenter)) {
            SelectionBar(selectedItems.size, items.isNotEmpty() && selectedItems.size == items.size,
                "推送到 NAS", vm::clearLocalSelection, vm::toggleLocalSelectAll,
                enabled = !vm.deleting && selectedItems.isNotEmpty()) { onPushToNas(selectedItems) }
        }
    }
}
