package com.tw.downloader.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import com.tw.downloader.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.LocalSort
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalVideosScreen(
    vm: WaterfallViewModel,
    onNavigateToPlayer: (List<LocalMediaItem>, Int) -> Unit,
) {
    val context = LocalContext.current
    val pullState = rememberPullToRefreshState()
    var searchExpanded by remember { mutableStateOf(vm.localSearchQuery.isNotEmpty()) }
    var replaceTargetId by remember { mutableStateOf<String?>(null) }
    var confirmDeleteTargets by remember { mutableStateOf<List<LocalMediaItem>>(emptyList()) }

    val items = vm.visibleLocalItems
    val allSelected = items.isNotEmpty() && items.all { it.uri in vm.localSelectedUris }

    val readPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    var hasVideoPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, readPermission) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasVideoPerm = granted
        vm.loadLocalVideos()
    }

    // Cover photo picker
    val coverPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val targetId = replaceTargetId
        replaceTargetId = null
        if (uri != null && targetId != null) {
            vm.replaceLocalCover(targetId, uri)
        }
    }

    LaunchedEffect(Unit) {
        vm.loadLocalVideos()
    }

    // Delete confirmation dialog
    if (confirmDeleteTargets.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmDeleteTargets = emptyList() },
            title = { Text("删除本地视频", color = PureWhite) },
            text = {
                val msg = if (confirmDeleteTargets.size == 1) {
                    "确定删除「${confirmDeleteTargets.first().title.take(40)}」？\n删除后会在历史中标记为「曾删除」，避免重复下载。"
                } else {
                    "确定删除选中的 ${confirmDeleteTargets.size} 个本地视频？\n删除后会在历史中标记为「曾删除」，避免重复下载。"
                }
                Text(msg, color = TextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
            },
            confirmButton = {
                TextButton(onClick = {
                    val toDelete = confirmDeleteTargets
                    confirmDeleteTargets = emptyList()
                    vm.deleteLocalItems(toDelete)
                }) { Text("删除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTargets = emptyList() }) {
                    Text("取消", color = TextSecondary)
                }
            },
            containerColor = Surface,
        )
    }

    Box(modifier = Modifier.fillMaxSize().background(Background)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .background(DouyinGradients.subtleAmbient),
        )
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "本地视频",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = PureWhite,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "${items.size}",
                    fontSize = 13.sp,
                    color = TextTertiary,
                )
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconCircleButton(
                        onClick = {
                            if (searchExpanded && vm.localSearchQuery.isNotEmpty()) {
                                vm.updateLocalSearch("")
                            }
                            searchExpanded = !searchExpanded
                        },
                        backgroundColor = if (searchExpanded || vm.localSearchQuery.isNotEmpty()) {
                            Accent.copy(alpha = 0.18f)
                        } else Fill,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_search),
                            contentDescription = "搜索",
                            tint = if (searchExpanded || vm.localSearchQuery.isNotEmpty()) Accent else TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = { if (items.isNotEmpty()) onNavigateToPlayer(items, 0) },
                        enabled = items.isNotEmpty(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_play_circle),
                            contentDescription = "沉浸播放",
                            tint = if (items.isNotEmpty()) TextPrimary else TextTertiary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconCircleButton(
                        onClick = { vm.toggleLocalSelectMode() },
                        backgroundColor = if (vm.localSelectMode) Accent.copy(alpha = 0.18f) else Fill,
                    ) {
                        Icon(
                            painter = painterResource(if (vm.localSelectMode) R.drawable.ic_dy_checkbox_on else R.drawable.ic_dy_checkbox_off),
                            contentDescription = "多选",
                            tint = if (vm.localSelectMode) Accent else TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconCircleButton(onClick = { vm.loadLocalVideos() }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_refresh),
                            contentDescription = "刷新",
                            tint = TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = searchExpanded,
                enter = expandVertically(spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                DouyinSearchBar(
                    query = vm.localSearchQuery,
                    placeholder = "搜索本地视频文件名、标题或 @作者",
                    onQueryChange = { vm.updateLocalSearch(it) },
                    onClear = { vm.updateLocalSearch("") },
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }

            if (!hasVideoPerm) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Surface)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "授予视频权限以完整读取 Movies/TwDownloader 目录",
                        fontSize = 11.5.sp,
                        color = TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "授权",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Accent,
                        modifier = Modifier
                            .clickable { permLauncher.launch(readPermission) }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            // Sort chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LocalSort.entries.forEach { sort ->
                    FilterChipPill(
                        label = sort.label,
                        active = vm.localSort == sort,
                        onClick = { vm.updateLocalSort(sort) },
                    )
                }
            }

            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Border))

            PullToRefreshBox(
                isRefreshing = vm.localLoading && items.isNotEmpty(),
                onRefresh = { vm.loadLocalVideos() },
                state = pullState,
                modifier = Modifier.weight(1f),
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        state = pullState,
                        isRefreshing = vm.localLoading && items.isNotEmpty(),
                        modifier = Modifier.align(Alignment.TopCenter),
                        containerColor = Surface,
                        color = Accent,
                    )
                },
            ) {
                when {
                    vm.localLoading && items.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            DouyinLoadingDots(dotSize = 9.dp, spread = 11.dp)
                        }
                    }
                    items.isEmpty() -> {
                        Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_dy_movie),
                                    contentDescription = null,
                                    tint = TextTertiary,
                                    modifier = Modifier.size(42.dp),
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    vm.localError.ifEmpty { "暂无本地视频" },
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = TextPrimary,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    if (vm.localError.isNotEmpty()) "请检查授权后下拉重试"
                                    else if (vm.localSearchQuery.isNotEmpty()) "未找到匹配的本地视频"
                                    else "在「发现」页下载的视频将保存在 Movies/TwDownloader",
                                    fontSize = 12.5.sp,
                                    color = TextTertiary,
                                )
                            }
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            contentPadding = PaddingValues(
                                start = 10.dp,
                                end = 10.dp,
                                top = 10.dp,
                                bottom = if (vm.localSelectMode || vm.localSelectedUris.isNotEmpty()) 112.dp else 94.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(items, key = { _, it -> it.uri }) { index, item ->
                                val thumbPath = item.coverPath ?: vm.localThumbOverrides[item.uri]
                                val video = remember(item, thumbPath) { item.toVideoEntry(thumbPath.orEmpty()) }
                                LocalVideoCard(
                                    item = item,
                                    thumbPath = thumbPath,
                                    isSelected = item.uri in vm.localSelectedUris,
                                    isLiked = vm.likes.isLiked(video),
                                    onToggleLike = if (vm.localSelectMode) null else ({ vm.likes.toggle(video) }),
                                    onClick = {
                                        if (vm.localSelectMode) {
                                            vm.toggleLocalSelect(item.uri)
                                        } else {
                                            onNavigateToPlayer(items, index)
                                        }
                                    },
                                    onLongClick = { vm.toggleLocalSelect(item.uri) },
                                    onToggleSelect = { vm.toggleLocalSelect(item.uri) },
                                    onReplaceCover = {
                                        replaceTargetId = item.id
                                        coverPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    onDelete = { confirmDeleteTargets = listOf(item) },
                                    onOpenAuthor = { openExternalUrl(context, item.authorUrl) },
                                    onOpenTweet = { openExternalUrl(context, item.tweetUrl) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom selection dock
        AnimatedVisibility(
            visible = vm.localSelectMode || vm.localSelectedUris.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
            ) + fadeIn(tween(200)),
            exit = slideOutVertically(targetOffsetY = { it }, animationSpec = tween(180)) + fadeOut(tween(150)),
        ) {
            FloatingSelectionDock(
                selectedCount = vm.localSelectedUris.size,
                allSelected = allSelected,
                primaryLabel = "删除",
                primaryEnabled = !vm.deleting && vm.localSelectedUris.isNotEmpty(),
                onCancel = { vm.clearLocalSelection() },
                onToggleAll = { vm.toggleLocalSelectAll() },
                onPrimary = {
                    confirmDeleteTargets = items.filter { it.uri in vm.localSelectedUris }
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalVideoCard(
    item: LocalMediaItem,
    thumbPath: String?,
    isSelected: Boolean,
    isLiked: Boolean,
    onToggleLike: (() -> Unit)?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onReplaceCover: () -> Unit,
    onDelete: () -> Unit,
    onOpenAuthor: () -> Unit,
    onOpenTweet: () -> Unit,
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val borderColor by animateColorAsState(
        if (isSelected) Accent else Color.Transparent,
        animationSpec = tween(180),
        label = "localCardBorder",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interactionSource, targetScale = 0.96f)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(12.dp))
                .background(Surface)
                .border(
                    width = if (isSelected) 2.dp else 0.5.dp,
                    color = if (isSelected) borderColor else Color.White.copy(alpha = 0.06f),
                    shape = RoundedCornerShape(12.dp),
                ),
        ) {
            if (!thumbPath.isNullOrEmpty()) {
                val model = remember(thumbPath, item.coverVersion) {
                    ImageRequest.Builder(context)
                        .data(File(thumbPath))
                        .memoryCacheKey("$thumbPath#${item.coverVersion}")
                        .diskCacheKey("$thumbPath#${item.coverVersion}")
                        .crossfade(true)
                        .build()
                }
                AsyncImage(
                    model = model,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_dy_play),
                        contentDescription = null,
                        tint = PureWhite.copy(alpha = 0.24f),
                        modifier = Modifier.size(30.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                        )
                    )
            )

            // Selection checkbox
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) Accent else Color.Black.copy(alpha = 0.45f))
                    .border(
                        1.5.dp,
                        if (isSelected) Accent else PureWhite.copy(alpha = 0.85f),
                        CircleShape,
                    )
                    .clickable(onClick = onToggleSelect),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(painter = painterResource(R.drawable.ic_dy_check_bold), contentDescription = null, tint = PureWhite, modifier = Modifier.size(13.dp))
                }
            }

            if (onToggleLike != null) {
                LikeButton(isLiked, onToggleLike, Modifier.align(Alignment.TopEnd).padding(6.dp))
            }

            // Bottom info bar
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    FormatUtils.fmtFileSize(item.sizeBytes),
                    fontSize = 10.5.sp,
                    color = PureWhite.copy(alpha = 0.9f),
                    fontWeight = FontWeight.Medium,
                )
                val dur = FormatUtils.fmtDuration(item.durationSec)
                if (dur.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.56f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        Text(dur, fontSize = 10.sp, color = PureWhite.copy(alpha = 0.92f))
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                item.title,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 32.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (item.tweetAccount.isNotEmpty()) {
                        Text(
                            "@${item.tweetAccount}",
                            fontSize = 11.sp,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clickable(enabled = item.authorUrl.isNotEmpty()) { onOpenAuthor() },
                        )
                    } else {
                        Text(
                            "本地",
                            fontSize = 11.sp,
                            color = TextTertiary,
                            maxLines = 1,
                        )
                    }
                    if (FormatUtils.safeHttpUrl(item.tweetUrl) != null) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_share_out),
                            contentDescription = "原帖",
                            tint = TextSecondary,
                            modifier = Modifier
                                .size(12.dp)
                                .clickable(onClick = onOpenTweet),
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "换封面",
                        fontSize = 11.sp,
                        color = TextSecondary,
                        modifier = Modifier
                            .clickable(onClick = onReplaceCover)
                            .padding(vertical = 2.dp),
                    )
                    Text("·", fontSize = 11.sp, color = TextTertiary)
                    Text(
                        "删除",
                        fontSize = 11.sp,
                        color = Accent,
                        modifier = Modifier
                            .clickable(onClick = onDelete)
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}
