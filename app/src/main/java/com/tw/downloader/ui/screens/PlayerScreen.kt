package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.tw.downloader.R
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.ui.components.openExternalUrl
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Immersive Douyin-style vertical player.
 *
 * Playback engine: one persistent TextureView below the pager (no surface churn), poster overlay
 * until the first frame of the settled page renders, 300ms startup buffer, 1GB disk cache and
 * neighbor head prefetch for remote feeds. Supports device-local, remote and NAS playlists.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    videos: List<VideoEntry>,
    initialIndex: Int,
    vm: WaterfallViewModel,
    playbackFactory: DataSource.Factory? = null,
    onBack: () -> Unit,
    onNeedMore: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activity = context as? Activity

    if (videos.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, videos.lastIndex),
        pageCount = { videos.size },
    )

    val playbackClient = remember(vm.proxyConfig) { vm.repo.getPlaybackClient() }
    val exoPlayer = remember(playbackClient, playbackFactory) {
        val cacheFactory: DataSource.Factory =
            playbackFactory ?: VideoCacheManager.createCacheDataSourceFactory(context, playbackClient)
        val dsFactory = DefaultDataSource.Factory(context, cacheFactory)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 300,
                /* bufferForPlaybackAfterRebufferMs = */ 800,
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            .setLoadControl(loadControl)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = if (vm.playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = if (vm.playerPrefs.muted) 0f else 1f
                setPlaybackSpeed(vm.playerPrefs.playbackRate)
            }
    }

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(false) }
    var showBuffering by remember { mutableStateOf(false) }
    var showSlowLoading by remember { mutableStateOf(false) }
    var renderedMediaId by remember { mutableStateOf<String?>(null) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekFraction by remember { mutableFloatStateOf(0f) }
    var playerError by remember { mutableStateOf("") }
    var isLandscape by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf<VideoEntry?>(null) }

    val playerListener = remember(exoPlayer) {
        object : Player.Listener {
            override fun onRenderedFirstFrame() {
                renderedMediaId = exoPlayer.currentMediaItem?.mediaId
                playerError = ""
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    playerError = ""
                    val d = exoPlayer.duration
                    if (d > 0) durationMs = d
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playerError = "视频加载失败：${error.errorCodeName}"
            }
        }
    }

    DisposableEffect(exoPlayer, playerListener) {
        exoPlayer.addListener(playerListener)
        onDispose { exoPlayer.removeListener(playerListener) }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
            isLandscape = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    LaunchedEffect(vm.playerPrefs, exoPlayer) {
        exoPlayer.volume = if (vm.playerPrefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (vm.playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(vm.playerPrefs.playbackRate)
    }

    val settledPage = pagerState.targetPage.takeIf { it in videos.indices } ?: pagerState.settledPage
    val settledEntry = videos.getOrNull(settledPage)
    val currentEntry = videos.getOrNull(pagerState.currentPage)

    LaunchedEffect(settledPage, settledEntry?.id, exoPlayer) {
        val entry = settledEntry ?: return@LaunchedEffect
        val currentId = exoPlayer.currentMediaItem?.mediaId
        if (currentId != entry.id) {
            renderedMediaId = null
            playerError = ""
            isSeeking = false
            seekFraction = 0f
            positionMs = 0L
            durationMs = (entry.durationSec ?: 0L) * 1000L
            exoPlayer.setMediaItem(
                ExoMediaItem.Builder().setUri(entry.src).setMediaId(entry.id).build(),
                C.TIME_UNSET,
            )
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        } else {
            exoPlayer.playWhenReady = true
        }
        if (!entry.isLocal && !entry.isNas && settledPage >= videos.size - 4) onNeedMore()
    }

    // Prefetch neighbor heads for remote feeds (discarded for local/NAS playlists)
    LaunchedEffect(pagerState.currentPage, videos, playbackFactory) {
        if (playbackFactory != null) return@LaunchedEffect
        val cur = pagerState.currentPage
        val neighbors = listOfNotNull(
            videos.getOrNull(cur + 1),
            videos.getOrNull(cur - 1),
            videos.getOrNull(cur + 2),
        ).filter { !it.isLocal && !it.isNas }.map { it.src }
        if (neighbors.isNotEmpty()) vm.prefetchVideoHeads(neighbors)
    }

    LaunchedEffect(isBuffering) {
        if (isBuffering) {
            delay(500)
            showBuffering = true
        } else {
            showBuffering = false
        }
    }

    val activeId = currentEntry?.id
    LaunchedEffect(activeId, renderedMediaId, playerError) {
        if (renderedMediaId != activeId && playerError.isEmpty()) {
            delay(1200)
            showSlowLoading = true
        } else {
            showSlowLoading = false
        }
    }

    LaunchedEffect(exoPlayer, settledPage) {
        while (true) {
            if (!isSeeking) positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val d = exoPlayer.duration
            if (d > 0) durationMs = d
            isPlaying = exoPlayer.isPlaying
            delay(200)
        }
    }

    BackHandler { onBack() }

    fun togglePlay() {
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        isPlaying = exoPlayer.isPlaying
    }

    fun settlePlayback() {
        val entry = videos.getOrNull(pagerState.targetPage) ?: return
        renderedMediaId = null
        playerError = ""
        exoPlayer.setMediaItem(
            ExoMediaItem.Builder().setUri(entry.src).setMediaId(entry.id).build(),
            C.TIME_UNSET,
        )
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    fun toggleLandscape() {
        isLandscape = !isLandscape
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    showDeleteConfirm?.let { target ->
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = null },
            title = { Text("删除本地视频", color = PureWhite) },
            text = { Text("确定删除「${target.title.take(40)}」？删除后会记录到历史，避免重复下载。", color = TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = null
                    vm.localItems.find { it.id == target.id }?.let { vm.deleteLocalItems(listOf(it)) }
                    if (videos.size <= 1) onBack()
                }) { Text("删除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = null }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PlayerBg),
    ) {
        // Persistent player surface underneath the pager (never recreated while swiping)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val view = LayoutInflater.from(ctx)
                    .inflate(R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView
                view.player = exoPlayer
                view
            },
            update = { view -> if (view.player !== exoPlayer) view.player = exoPlayer },
        )

        val pagerFlingBehavior = PagerDefaults.flingBehavior(
            state = pagerState,
            pagerSnapDistance = PagerSnapDistance.atMost(1),
            snapAnimationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
            snapPositionalThreshold = 0.18f,
        )

        VerticalPager(
            state = pagerState,
            flingBehavior = pagerFlingBehavior,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val entry = videos.getOrNull(page) ?: return@VerticalPager
            val isPlayerPage = page == settledPage
            val frameReady = isPlayerPage && renderedMediaId == entry.id && playerError.isEmpty()

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (frameReady) Color.Transparent else Color.Black)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = isPlayerPage,
                    ) {
                        if (playerError.isNotEmpty()) settlePlayback() else togglePlay()
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (!frameReady) {
                    AsyncImage(
                        model = posterModel(entry.poster),
                        contentDescription = entry.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (isPlayerPage && frameReady && !isPlaying && !isBuffering && playerError.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            contentDescription = "播放",
                            tint = PureWhite.copy(alpha = 0.92f),
                            modifier = Modifier.size(40.dp),
                        )
                    }
                }
            }
        }

        // Center buffering / slow-load spinner (delayed to avoid flashing on cache hits)
        if (playerError.isEmpty() && (showBuffering || showSlowLoading)) {
            CircularProgressIndicator(
                color = PureWhite.copy(alpha = 0.85f),
                strokeWidth = 2.5.dp,
                modifier = Modifier.align(Alignment.Center).size(36.dp),
            )
        }

        // Error overlay
        if (playerError.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xE60C0E16))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = Accent,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    playerError,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Fill)
                            .clickable { settlePlayback() }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    ) {
                        Text("重试", fontSize = 12.5.sp, color = PureWhite)
                    }
                    if (FormatUtils.safeHttpUrl(currentEntry?.tweetUrl) != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Accent)
                                .clickable { openExternalUrl(context, currentEntry?.tweetUrl) }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text("打开原帖", fontSize = 12.5.sp, color = PureWhite)
                        }
                    }
                }
            }
        }

        if (currentEntry != null) {
            val entry = currentEntry
            val isRemote = !entry.isLocal && !entry.isNas
            val isDownloading = entry.id in vm.downloadingIds
            val progress = vm.downloadProgressMap[entry.id]
            val speed = vm.downloadSpeedMap[entry.id] ?: 0L
            val isDownloaded = entry.id in vm.downloadedIds ||
                vm.items.find { it.id == entry.id }?.downloaded == true
            val isResolving = entry.id in vm.resolvingSourceIds
            val rel = if (entry.tweetAccount.isNotEmpty()) {
                val norm = vm.repo.historyDb.normalizeHandle(entry.tweetAccount)
                when {
                    vm.follows.any { it.handle == norm } -> AuthorRelation.FOLLOW
                    vm.blocks.any { it.handle == norm } -> AuthorRelation.BLOCK
                    else -> AuthorRelation.NONE
                }
            } else {
                AuthorRelation.NONE
            }

            // Bottom gradient scrim for caption legibility
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                        ),
                    ),
            )

            // Bottom-left caption overlay
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 14.dp, end = 74.dp, bottom = 54.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val authorText = when {
                        entry.tweetAccount.isNotEmpty() -> "@${entry.tweetAccount}"
                        entry.isLocal -> "@本地"
                        entry.isNas -> "@NAS"
                        else -> "@${entry.id.take(16)}"
                    }
                    Text(
                        text = authorText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PureWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clickable(enabled = FormatUtils.safeHttpUrl(entry.authorUrl) != null) {
                                openExternalUrl(context, entry.authorUrl)
                            },
                    )
                    val relTime = FormatUtils.fmtRelativeTime(entry.postedAt)
                    if (relTime.isNotEmpty()) {
                        Text("· $relTime", fontSize = 12.sp, color = PureWhite.copy(alpha = 0.72f))
                    }
                    val durLabel = FormatUtils.fmtDuration(entry.durationSec)
                    if (durLabel.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(durLabel, fontSize = 10.5.sp, color = PureWhite.copy(alpha = 0.9f))
                        }
                    }
                }
                if (entry.title.isNotEmpty()) {
                    Text(
                        text = entry.title,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        color = PureWhite.copy(alpha = 0.92f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Right-side Douyin action rail
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .statusBarsPadding()
                    .padding(end = 10.dp, bottom = 60.dp, top = 56.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (isRemote && entry.tweetAccount.isNotEmpty()) {
                    val followed = rel == AuthorRelation.FOLLOW
                    RailActionButton(
                        label = if (followed) "已关注" else "关注",
                        circleColor = if (followed) Accent else Color.White.copy(alpha = 0.14f),
                        onClick = {
                            vm.setAuthorRelation(
                                entry.tweetAccount,
                                if (followed) AuthorRelation.NONE else AuthorRelation.FOLLOW,
                            )
                        },
                    ) {
                        Icon(
                            if (followed) Icons.Rounded.Person else Icons.Outlined.PersonAdd,
                            contentDescription = "关注",
                            tint = PureWhite,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                if (entry.favorite != null) {
                    RailStatBadge(FormatUtils.fmtCount(entry.favorite)) {
                        Icon(
                            Icons.Outlined.FavoriteBorder,
                            contentDescription = "收藏",
                            tint = PureWhite,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (entry.pv != null && entry.pv > 0L) {
                    RailStatBadge(FormatUtils.fmtCount(entry.pv)) {
                        Icon(
                            Icons.Outlined.Visibility,
                            contentDescription = "播放",
                            tint = PureWhite,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                if (entry.commentCount != null && entry.commentCount > 0L) {
                    RailStatBadge(FormatUtils.fmtCount(entry.commentCount)) {
                        Icon(
                            Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "评论",
                            tint = PureWhite,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (isRemote) {
                    val circleBg = when {
                        isDownloaded -> Success.copy(alpha = 0.85f)
                        isDownloading -> Accent.copy(alpha = 0.6f)
                        else -> Accent
                    }
                    RailActionButton(
                        label = when {
                            isDownloading && progress != null -> "$progress%"
                            isDownloading -> "下载中"
                            isDownloaded -> "已下载"
                            else -> "下载"
                        },
                        circleColor = circleBg,
                        enabled = entry.src.isNotBlank() && !isDownloaded,
                        onClick = { vm.downloadSingle(entry) },
                    ) {
                        when {
                            isDownloading -> CircularProgressIndicator(
                                color = PureWhite,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                            isDownloaded -> Icon(
                                Icons.Rounded.Check,
                                contentDescription = "已下载",
                                tint = PureWhite,
                                modifier = Modifier.size(19.dp),
                            )
                            else -> Icon(
                                Icons.Outlined.Download,
                                contentDescription = "下载",
                                tint = PureWhite,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }

                if (entry.isLocal) {
                    RailActionButton(
                        label = "截封面",
                        onClick = { vm.captureLocalCover(entry.id, entry.src, positionMs) },
                    ) {
                        Icon(
                            Icons.Outlined.PhotoCamera,
                            contentDescription = "截帧作封面",
                            tint = PureWhite,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    RailActionButton(
                        label = "删除",
                        circleColor = Accent.copy(alpha = 0.25f),
                        onClick = { showDeleteConfirm = entry },
                    ) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "删除",
                            tint = PureWhite,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (isRemote) {
                    if (FormatUtils.safeHttpUrl(entry.tweetUrl) != null) {
                        RailActionButton(
                            label = "原帖",
                            onClick = { openExternalUrl(context, entry.tweetUrl) },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = "原帖",
                                tint = PureWhite,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else if (entry.urlCd.isNotEmpty()) {
                        RailActionButton(
                            label = if (isResolving) "获取中" else "来源",
                            enabled = !isResolving,
                            onClick = { vm.items.find { it.id == entry.id }?.let { vm.resolveSource(it) } },
                        ) {
                            if (isResolving) {
                                CircularProgressIndicator(
                                    color = PureWhite,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier.size(16.dp),
                                )
                            } else {
                                Icon(
                                    Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = "来源",
                                    tint = PureWhite,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                if (isRemote) {
                    RailActionButton(
                        label = "忽略",
                        onClick = {
                            vm.items.find { it.id == entry.id }?.let { vm.toggleIgnore(it) }
                            if (pagerState.currentPage < videos.size - 1) {
                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                            }
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = "忽略",
                            tint = PureWhite,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (isRemote && entry.tweetAccount.isNotEmpty()) {
                    val blocked = rel == AuthorRelation.BLOCK
                    RailActionButton(
                        label = if (blocked) "已屏蔽" else "屏蔽",
                        circleColor = if (blocked) Accent.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.14f),
                        onClick = {
                            vm.setAuthorRelation(
                                entry.tweetAccount,
                                if (blocked) AuthorRelation.NONE else AuthorRelation.BLOCK,
                            )
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Block,
                            contentDescription = "屏蔽",
                            tint = PureWhite,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }

                RailActionButton(
                    label = "倍速",
                    onClick = { vm.cyclePlayerRate() },
                ) {
                    Text(
                        text = "${vm.playerPrefs.playbackRate}X",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = PureWhite,
                    )
                }

                RailActionButton(
                    label = if (vm.playerPrefs.muted) "静音" else "声音",
                    circleColor = if (!vm.playerPrefs.muted) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.14f),
                    onClick = { vm.togglePlayerMuted() },
                ) {
                    Icon(
                        if (vm.playerPrefs.muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = "声音",
                        tint = PureWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }

                RailActionButton(
                    label = "循环",
                    circleColor = if (vm.playerPrefs.loop) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.14f),
                    onClick = { vm.togglePlayerLoop() },
                ) {
                    Icon(
                        Icons.Outlined.Repeat,
                        contentDescription = "循环",
                        tint = PureWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }

                RailActionButton(
                    label = if (isLandscape) "竖屏" else "横屏",
                    onClick = { toggleLandscape() },
                ) {
                    Icon(
                        Icons.Outlined.ScreenRotation,
                        contentDescription = "横屏",
                        tint = PureWhite,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }

            // Top bar: back + page counter
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.42f))
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = PureWhite,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.42f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        "${pagerState.currentPage + 1} / ${videos.size}",
                        fontSize = 12.sp,
                        color = PureWhite.copy(alpha = 0.88f),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Bottom seekbar + download progress
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                val safeDuration = durationMs.coerceAtLeast(1L)
                val displayFraction = if (isSeeking) {
                    seekFraction
                } else {
                    (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                }
                if (isDownloading && progress != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 4.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.weight(1f).height(2.5.dp).clip(RoundedCornerShape(2.dp)),
                            color = Success,
                            trackColor = Color.White.copy(alpha = 0.15f),
                        )
                        Text(
                            if (speed > 0) "$progress% · ${FormatUtils.fmtFileSize(speed)}/s" else "$progress%",
                            fontSize = 10.sp,
                            color = AccentCyan,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        FormatUtils.fmtDurationMs(if (isSeeking) (seekFraction * safeDuration).toLong() else positionMs),
                        fontSize = 10.5.sp,
                        color = PureWhite.copy(alpha = 0.82f),
                    )
                    Slider(
                        value = displayFraction,
                        onValueChange = {
                            isSeeking = true
                            seekFraction = it
                        },
                        onValueChangeFinished = {
                            val target = (seekFraction * safeDuration).toLong()
                            exoPlayer.seekTo(target)
                            positionMs = target
                            isSeeking = false
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = PureWhite,
                            activeTrackColor = Accent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                        ),
                        modifier = Modifier.weight(1f).height(32.dp),
                    )
                    Text(
                        FormatUtils.fmtDurationMs(durationMs),
                        fontSize = 10.5.sp,
                        color = PureWhite.copy(alpha = 0.65f),
                    )
                }
            }
        }
    }
}

private fun posterModel(path: String): Any? = when {
    path.isEmpty() -> null
    path.startsWith("/") -> File(path)
    else -> path
}

@Composable
private fun RailActionButton(
    label: String,
    circleColor: Color = Color.White.copy(alpha = 0.14f),
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (enabled) circleColor else circleColor.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
        Text(
            label,
            fontSize = 10.5.sp,
            color = PureWhite.copy(alpha = if (enabled) 0.9f else 0.5f),
            maxLines = 1,
        )
    }
}

@Composable
private fun RailStatBadge(
    label: String,
    icon: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
        Text(label, fontSize = 10.5.sp, color = PureWhite.copy(alpha = 0.9f), maxLines = 1)
    }
}
