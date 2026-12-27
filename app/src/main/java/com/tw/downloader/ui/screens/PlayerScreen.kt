package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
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
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.tw.downloader.R
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.PlayerPrefs
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.components.openExternalUrl
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Immersive vertical-swipe Douyin-style player mirroring FeedPlayerOverlay.vue & ModernVideoPlayer.vue.
 * Uses a single proxy-aware ExoPlayer bound to the settled page for smooth swiping and zero OOM.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    videos: List<VideoEntry>,
    initialIndex: Int,
    okHttpClient: OkHttpClient,
    playerPrefs: PlayerPrefs,
    onToggleMute: () -> Unit,
    onToggleLoop: () -> Unit,
    onCycleRate: () -> Unit,
    onBack: () -> Unit,
    onDownload: (VideoEntry) -> Unit = {},
    downloadingIds: Set<String> = emptySet(),
    downloadProgressMap: Map<String, Int> = emptyMap(),
    downloadedIds: Set<String> = emptySet(),
    deletedBeforeIds: Set<String> = emptySet(),
    authorRelationProvider: (String) -> AuthorRelation = { AuthorRelation.NONE },
    onSetAuthorRelation: (String, AuthorRelation) -> Unit = { _, _ -> },
    onIgnore: (VideoEntry) -> Unit = {},
    onResolveSource: (VideoEntry) -> Unit = {},
    resolvingSourceIds: Set<String> = emptySet(),
    onCaptureCover: (VideoEntry, Long) -> Unit = { _, _ -> },
    onDeleteLocal: (VideoEntry) -> Unit = {},
    onNeedMore: () -> Unit = {},
    posterOverrideProvider: (String) -> String? = { null },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val safeInitial = initialIndex.coerceIn(0, (videos.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = safeInitial,
        pageCount = { videos.size.coerceAtLeast(1) },
    )

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(false) }
    var playbackError by remember { mutableStateOf("") }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekFraction by remember { mutableFloatStateOf(0f) }
    var showDeleteConfirm by remember { mutableStateOf<VideoEntry?>(null) }

    // Build proxy-aware ExoPlayer so remote streams work through configured HTTP proxy
    val exoPlayer = remember(okHttpClient) {
        val httpFactory = OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36")
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
            .apply {
                playWhenReady = true
                repeatMode = if (playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = if (playerPrefs.muted) 0f else 1f
                setPlaybackSpeed(playerPrefs.playbackRate)
            }
    }

    // Sync player preferences reactively
    LaunchedEffect(playerPrefs, exoPlayer) {
        exoPlayer.volume = if (playerPrefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(playerPrefs.playbackRate)
    }

    // Listen to player events
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    playbackError = ""
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playbackError = "视频加载失败：${error.errorCodeName}"
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            val activity = context as? Activity
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    // Load video whenever settled page changes
    val currentPage = pagerState.currentPage
    val currentEntry = videos.getOrNull(currentPage)

    LaunchedEffect(currentPage, videos.getOrNull(currentPage)?.src) {
        val entry = videos.getOrNull(currentPage) ?: return@LaunchedEffect
        positionMs = 0L
        durationMs = (entry.durationSec ?: 0L) * 1000L
        if (entry.src.isBlank()) {
            playbackError = "未获取到视频播放地址"
            exoPlayer.stop()
            return@LaunchedEffect
        }
        playbackError = ""
        isBuffering = true
        exoPlayer.setMediaItem(ExoMediaItem.fromUri(entry.src))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        // Pre-fetch more items when approaching end of list
        if (currentPage >= videos.size - 3) {
            onNeedMore()
        }
    }

    // Poll playback position smoothly for seekbar
    LaunchedEffect(exoPlayer, currentPage) {
        while (true) {
            if (!isSeeking) {
                positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                val d = exoPlayer.duration
                if (d > 0L) durationMs = d
            }
            delay(250L)
        }
    }

    BackHandler(onBack = onBack)

    // Confirm local delete dialog
    showDeleteConfirm?.let { target ->
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = null },
            title = { Text("删除本地视频", color = PureWhite) },
            text = { Text("确定删除「${target.title.take(40)}」？删除后会记录到历史，避免重复下载。", color = TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = null
                    onDeleteLocal(target)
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
        if (videos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无可播放视频", color = TextSecondary, fontSize = 14.sp)
            }
        } else {
            VerticalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize(),
            ) { pageIndex ->
                val entry = videos[pageIndex]
                val isActive = pageIndex == pagerState.currentPage
                val poster = posterOverrideProvider(entry.id) ?: entry.poster
                val rel = if (entry.tweetAccount.isNotEmpty()) {
                    authorRelationProvider(entry.tweetAccount)
                } else AuthorRelation.NONE
                val isDownloading = entry.id in downloadingIds
                val progress = downloadProgressMap[entry.id]
                val isDownloaded = entry.id in downloadedIds && entry.id !in deletedBeforeIds
                val isResolving = entry.id in resolvingSourceIds

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                ) {
                    // Poster background for adjacent pages or while loading
                    if (poster.isNotEmpty()) {
                        AsyncImage(
                            model = poster,
                            contentDescription = entry.title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    // Active TextureView PlayerView
                    if (isActive && entry.src.isNotBlank() && playbackError.isEmpty()) {
                        AndroidView(
                            factory = { ctx ->
                                (LayoutInflater.from(ctx).inflate(
                                    R.layout.player_view_texture,
                                    null,
                                    false,
                                ) as PlayerView).apply {
                                    player = exoPlayer
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                }
                            },
                            update = { view ->
                                if (view.player !== exoPlayer) view.player = exoPlayer
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    // Tap stage to toggle play / pause
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (isActive && playbackError.isEmpty()) {
                                    if (exoPlayer.isPlaying) {
                                        exoPlayer.pause()
                                    } else {
                                        exoPlayer.play()
                                    }
                                }
                            },
                    )

                    // Buffering spinner
                    if (isActive && isBuffering && playbackError.isEmpty()) {
                        CircularProgressIndicator(
                            color = PureWhite.copy(alpha = 0.85f),
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.align(Alignment.Center).size(36.dp),
                        )
                    }

                    // Paused play icon indicator
                    if (isActive && !isPlaying && !isBuffering && playbackError.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.Center)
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

                    // Playback error overlay
                    if (isActive && playbackError.isNotEmpty()) {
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
                                playbackError,
                                color = TextPrimary,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (entry.src.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Fill)
                                            .clickable {
                                                playbackError = ""
                                                isBuffering = true
                                                exoPlayer.setMediaItem(ExoMediaItem.fromUri(entry.src))
                                                exoPlayer.prepare()
                                                exoPlayer.playWhenReady = true
                                            }
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                    ) {
                                        Text("重试", fontSize = 12.5.sp, color = PureWhite)
                                    }
                                }
                                if (FormatUtils.safeHttpUrl(entry.tweetUrl) != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Accent)
                                            .clickable { openExternalUrl(context, entry.tweetUrl) }
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                    ) {
                                        Text("打开原帖", fontSize = 12.5.sp, color = PureWhite)
                                    }
                                }
                            }
                        }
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
                                )
                            )
                    )

                    // Bottom-left caption overlay (matching feed-caption)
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
                            val authorText = entry.tweetAccount.ifEmpty { entry.id.take(16) }
                            Text(
                                text = "@$authorText",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = PureWhite,
                                modifier = Modifier.clickable(
                                    enabled = FormatUtils.safeHttpUrl(entry.authorUrl) != null
                                ) { openExternalUrl(context, entry.authorUrl) },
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

                    // Right-side Douyin vertical action rail (matching feed-rail)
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
                        if (entry.tweetAccount.isNotEmpty()) {
                            val followed = rel == AuthorRelation.FOLLOW
                            RailActionButton(
                                label = if (followed) "已关注" else "关注",
                                circleColor = if (followed) Accent else Color.White.copy(alpha = 0.14f),
                                onClick = {
                                    onSetAuthorRelation(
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

                        if (!entry.isLocal) {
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
                                enabled = entry.src.isNotBlank() && !isDownloading && !isDownloaded,
                                onClick = { onDownload(entry) },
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
                        } else {
                            RailActionButton(
                                label = "截封面",
                                onClick = { onCaptureCover(entry, positionMs) },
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

                        // Original tweet / resolve source
                        if (FormatUtils.safeHttpUrl(entry.tweetUrl) != null) {
                            RailActionButton(
                                label = "原帖",
                                onClick = { openExternalUrl(context, entry.tweetUrl) },
                            ) {
                                Icon(
                                    Icons.Outlined.OpenInNew,
                                    contentDescription = "原帖",
                                    tint = PureWhite,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else if (!entry.isLocal && entry.urlCd.isNotEmpty()) {
                            RailActionButton(
                                label = if (isResolving) "获取中" else "来源",
                                enabled = !isResolving,
                                onClick = { onResolveSource(entry) },
                            ) {
                                if (isResolving) {
                                    CircularProgressIndicator(
                                        color = PureWhite,
                                        strokeWidth = 1.8.dp,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Icon(
                                        Icons.Outlined.OpenInNew,
                                        contentDescription = "来源",
                                        tint = PureWhite,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        if (!entry.isLocal) {
                            RailActionButton(
                                label = "忽略",
                                onClick = {
                                    onIgnore(entry)
                                    if (pageIndex < videos.size - 1) {
                                        scope.launch { pagerState.animateScrollToPage(pageIndex + 1) }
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

                        if (entry.tweetAccount.isNotEmpty()) {
                            val blocked = rel == AuthorRelation.BLOCK
                            RailActionButton(
                                label = if (blocked) "已屏蔽" else "屏蔽",
                                circleColor = if (blocked) Accent.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.14f),
                                onClick = {
                                    onSetAuthorRelation(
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

                        // Playback rate
                        RailActionButton(
                            label = "倍速",
                            onClick = onCycleRate,
                        ) {
                            val rateText = if (playerPrefs.playbackRate == playerPrefs.playbackRate.toInt().toFloat()) {
                                "${playerPrefs.playbackRate.toInt()}x"
                            } else {
                                "${playerPrefs.playbackRate}x"
                            }
                            Text(rateText, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = PureWhite)
                        }

                        // Mute / unmute
                        RailActionButton(
                            label = if (playerPrefs.muted) "静音" else "声音",
                            circleColor = if (!playerPrefs.muted) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.14f),
                            onClick = onToggleMute,
                        ) {
                            Icon(
                                if (playerPrefs.muted) Icons.Outlined.VolumeOff else Icons.Outlined.VolumeUp,
                                contentDescription = "声音",
                                tint = PureWhite,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        // Loop toggle
                        RailActionButton(
                            label = "循环",
                            circleColor = if (playerPrefs.loop) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.14f),
                            onClick = onToggleLoop,
                        ) {
                            Icon(
                                Icons.Outlined.Repeat,
                                contentDescription = "循环",
                                tint = PureWhite,
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        // Rotate landscape / portrait
                        RailActionButton(
                            label = "横屏",
                            onClick = {
                                val activity = context as? Activity
                                activity?.requestedOrientation =
                                    if (activity?.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE) {
                                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                                    } else {
                                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                    }
                            },
                        ) {
                            Icon(
                                Icons.Outlined.ScreenRotation,
                                contentDescription = "横屏",
                                tint = PureWhite,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }

            // ── Top Bar: Back + Counter ──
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
                        "${currentPage + 1} / ${videos.size}",
                        fontSize = 12.sp,
                        color = PureWhite.copy(alpha = 0.88f),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // ── Bottom Seekbar & Time Readout ──
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                val safeDuration = durationMs.coerceAtLeast(1L)
                val displayFraction = if (isSeeking) seekFraction else (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                val currentDownloadPct = currentEntry?.let { downloadProgressMap[it.id] }
                if (currentEntry != null && currentDownloadPct != null && currentEntry.id in downloadingIds) {
                    LinearProgressIndicator(
                        progress = { currentDownloadPct / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = Success,
                        trackColor = Color.White.copy(alpha = 0.15f),
                    )
                    Spacer(Modifier.height(4.dp))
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
