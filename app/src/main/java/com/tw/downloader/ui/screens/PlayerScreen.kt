package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.annotation.DrawableRes
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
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
import com.tw.downloader.ui.components.DouyinEaseOut
import com.tw.downloader.ui.components.DouyinGradientButton
import com.tw.downloader.ui.components.DouyinGradients
import com.tw.downloader.ui.components.DouyinHeartBurstItem
import com.tw.downloader.ui.components.DouyinInitialAvatar
import com.tw.downloader.ui.components.DouyinLoadingDots
import com.tw.downloader.ui.components.DouyinVinylDisc
import com.tw.downloader.ui.components.HeartBurst
import com.tw.downloader.ui.components.bounceClickable
import com.tw.downloader.ui.components.openExternalUrl
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/**
 * Immersive Douyin-style vertical player.
 *
 * Preserves single persistent TextureView below the pager (zero surface churn), poster overlay
 * until first frame renders, 300ms startup buffer, 1GB disk cache and neighbor prefetch.
 * Adds double-tap heart burst, spinning vinyl disc, ultra-thin neon progress bar, and clean
 * action rail + translucent More sheet.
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
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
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
    var showMoreSheet by remember { mutableStateOf(false) }
    var playerWidthPx by remember { mutableFloatStateOf(1080f) }
    var playerHeightPx by remember { mutableFloatStateOf(2200f) }
    val heartBursts = remember { mutableStateListOf<HeartBurst>() }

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

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumeOnStart by remember(exoPlayer) { mutableStateOf(false) }
    DisposableEffect(lifecycle, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    resumeOnStart = exoPlayer.playWhenReady
                    exoPlayer.pause()
                }
                Lifecycle.Event.ON_START -> {
                    if (resumeOnStart) exoPlayer.play()
                    resumeOnStart = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(exoPlayer) {
        onDispose { exoPlayer.release() }
    }
    DisposableEffect(activity) {
        val originalOrientation = activity?.requestedOrientation
        onDispose {
            if (originalOrientation != null) activity.requestedOrientation = originalOrientation
        }
    }

    fun playWhenVisible() {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) exoPlayer.play()
        else resumeOnStart = true
    }

    LaunchedEffect(vm.playerPrefs, exoPlayer) {
        exoPlayer.volume = if (vm.playerPrefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (vm.playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(vm.playerPrefs.playbackRate)
    }

    val settledPage = pagerState.targetPage.takeIf { it in videos.indices } ?: pagerState.settledPage
    val settledEntry = videos.getOrNull(settledPage)
    val currentEntry = videos.getOrNull(pagerState.currentPage)

    LaunchedEffect(settledPage, settledEntry?.id, settledEntry?.src, exoPlayer) {
        val entry = settledEntry ?: return@LaunchedEffect
        val currentId = exoPlayer.currentMediaItem?.mediaId
        if (currentId != entry.id || exoPlayer.currentMediaItem?.localConfiguration?.uri.toString() != entry.src) {
            renderedMediaId = null
            playerError = ""
            isSeeking = false
            seekFraction = 0f
            positionMs = 0L
            durationMs = (entry.durationSec ?: 0L) * 1000L
            exoPlayer.setMediaItem(
                entry.toPlayerMediaItem(),
                C.TIME_UNSET,
            )
            exoPlayer.prepare()
            playWhenVisible()
        }
        if (!entry.isLocal && !entry.isNas && settledPage >= videos.size - 4) onNeedMore()
    }

    // Prefetch neighbor heads for remote feeds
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
            delay(450)
            showBuffering = true
        } else {
            showBuffering = false
        }
    }

    val activeId = currentEntry?.id
    LaunchedEffect(activeId, renderedMediaId, playerError) {
        if (renderedMediaId != activeId && playerError.isEmpty()) {
            delay(1000)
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
            delay(120)
        }
    }

    BackHandler {
        if (showMoreSheet) showMoreSheet = false else onBack()
    }

    fun togglePlay() {
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0)
            playWhenVisible()
        } else if (exoPlayer.playWhenReady) exoPlayer.pause() else playWhenVisible()
        isPlaying = exoPlayer.isPlaying
    }

    fun settlePlayback() {
        val entry = videos.getOrNull(pagerState.targetPage) ?: return
        renderedMediaId = null
        playerError = ""
        exoPlayer.setMediaItem(
            entry.toPlayerMediaItem(),
            C.TIME_UNSET,
        )
        exoPlayer.prepare()
        playWhenVisible()
    }

    fun toggleLandscape() {
        isLandscape = !isLandscape
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    fun spawnHeart(offset: Offset) {
        val colors = listOf(Accent, AccentSoft, Color(0xFFFF2E63), AccentCyan)
        heartBursts.add(
            HeartBurst(
                id = System.nanoTime(),
                x = offset.x,
                y = offset.y,
                rotation = Random.nextFloat() * 34f - 17f,
                color = colors[Random.nextInt(colors.size)],
            ),
        )
    }

    showDeleteConfirm?.let { target ->
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = null },
            title = { Text("删除本地视频", color = PureWhite) },
            text = {
                Text(
                    "确定删除「${target.title.take(40)}」？删除后会记录到历史，避免重复下载。",
                    color = TextSecondary,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = null
                    vm.localItems.find { it.uri == target.src }?.let { vm.deleteLocalItems(listOf(it)) }
                }) { Text("删除", color = Accent, fontWeight = FontWeight.SemiBold) }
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
            .background(PlayerBg)
            .onSizeChanged {
                playerWidthPx = it.width.coerceAtLeast(1).toFloat()
                playerHeightPx = it.height.coerceAtLeast(1).toFloat()
            },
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
            val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
            val posterScale = (1f - abs(pageOffset) * 0.04f).coerceIn(0.95f, 1f)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (frameReady) Color.Transparent else PlayerBg)
                    .pointerInput(entry, isPlayerPage, playerError) {
                        if (!isPlayerPage) return@pointerInput
                        detectTapGestures(
                            onTap = {
                                if (playerError.isNotEmpty()) settlePlayback() else togglePlay()
                            },
                            onDoubleTap = { offset ->
                                vm.likes.setLiked(entry, true)
                                spawnHeart(offset)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (!frameReady) {
                    AsyncImage(
                        model = posterModel(entry.poster),
                        contentDescription = entry.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = posterScale
                                scaleY = posterScale
                            },
                    )
                }

                // Spring-animated center play icon when paused
                AnimatedVisibility(
                    visible = isPlayerPage && frameReady && !isPlaying && !isBuffering && playerError.isEmpty(),
                    enter = fadeIn(tween(150)) + scaleIn(
                        initialScale = 1.4f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                    ),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.72f, animationSpec = tween(140)),
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.36f))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_play),
                            contentDescription = "播放",
                            tint = PureWhite.copy(alpha = 0.94f),
                            modifier = Modifier.size(40.dp),
                        )
                    }
                }
            }
        }

        // Double-tap floating hearts overlay
        heartBursts.forEach { burst ->
            key(burst.id) {
                DouyinHeartBurstItem(
                    burst = burst,
                    onFinished = { finishedId -> heartBursts.removeAll { it.id == finishedId } },
                )
            }
        }

        // Iconic Douyin dual-dot loading indicator (delayed to avoid flashing on cache hits)
        AnimatedVisibility(
            visible = playerError.isEmpty() && (showBuffering || showSlowLoading),
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.Black.copy(alpha = 0.35f))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                DouyinLoadingDots(dotSize = 10.dp, spread = 12.dp)
            }
        }

        // Error overlay
        AnimatedVisibility(
            visible = playerError.isNotEmpty(),
            enter = fadeIn(tween(200)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 32.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xE812121A))
                    .border(0.6.dp, BorderStrong, RoundedCornerShape(18.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_dy_error),
                    contentDescription = null,
                    tint = Accent,
                    modifier = Modifier.size(30.dp),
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
                            .clip(RoundedCornerShape(50))
                            .background(Fill)
                            .bounceClickable { settlePlayback() }
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text("重试", fontSize = 12.5.sp, color = PureWhite, fontWeight = FontWeight.Medium)
                    }
                    if (FormatUtils.safeHttpUrl(currentEntry?.tweetUrl) != null) {
                        DouyinGradientButton(
                            text = "打开原帖",
                            onClick = { openExternalUrl(context, currentEntry?.tweetUrl) },
                            height = 34.dp,
                        )
                    }
                }
            }
        }

        if (currentEntry != null) {
            val entry = currentEntry
            val isRemote = !entry.isLocal && !entry.isNas
            val download = if (isRemote) vm.downloadProgress(entry.id) else null
            val isDownloading = download != null
            val progress = download?.percent
            val speed = download?.bytesPerSec ?: 0L
            val isDownloaded = vm.isDownloaded(entry.id, entry.urlCd)
            val isResolving = entry.id in vm.resolvingSourceIds
            val isLiked = vm.likes.isLiked(entry)
            val rel = vm.relation(entry.tweetAccount)
            val followed = rel == AuthorRelation.FOLLOW
            val blocked = rel == AuthorRelation.BLOCK

            // Top atmospheric scrim
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(110.dp)
                    .background(DouyinGradients.playerTopScrim),
            )

            // Bottom atmospheric scrim
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(DouyinGradients.playerBottomScrim),
            )

            // Top bar: back + page counter + quick speed pill
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.28f))
                            .bounceClickable(pressedScale = 0.88f, onClick = onBack),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_back),
                            contentDescription = "返回",
                            tint = PureWhite,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.28f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            "${pagerState.currentPage + 1} / ${videos.size}",
                            fontSize = 11.5.sp,
                            color = PureWhite.copy(alpha = 0.9f),
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                // Quick speed & mute indicator pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(
                                if (vm.playerPrefs.playbackRate != 1f) Accent.copy(alpha = 0.72f)
                                else Color.Black.copy(alpha = 0.28f),
                            )
                            .bounceClickable { vm.cyclePlayerRate() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            "${vm.playerPrefs.playbackRate}x",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PureWhite,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.28f))
                            .bounceClickable { vm.togglePlayerMuted() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(if (vm.playerPrefs.muted) R.drawable.ic_dy_volume_off else R.drawable.ic_dy_volume_on),
                            contentDescription = "声音",
                            tint = if (vm.playerPrefs.muted) AccentSoft else PureWhite,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }

            // Bottom-left clean Douyin caption overlay (fades slightly while seeking)
            val captionAlpha by animateFloatAsState(
                targetValue = if (isSeeking) 0.25f else 1f,
                animationSpec = tween(160),
                label = "captionAlpha",
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 14.dp, end = 80.dp, bottom = 36.dp)
                    .graphicsLayer { alpha = captionAlpha },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val authorText = when {
                        entry.tweetAccount.isNotEmpty() -> "@${entry.tweetAccount}"
                        entry.isLocal -> "@本地视频"
                        entry.isNas -> "@NAS 共享"
                        else -> "@${entry.id.take(16)}"
                    }
                    Text(
                        text = authorText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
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
                        Text("· $relTime", fontSize = 12.sp, color = PureWhite.copy(alpha = 0.68f))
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
                // Compact duration / download progress meta line
                if (isDownloading && progress != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(110.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.18f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth((progress / 100f).coerceIn(0f, 1f))
                                    .background(DouyinGradients.neon),
                            )
                        }
                        Text(
                            if (speed > 0) "$progress% · ${FormatUtils.fmtFileSize(speed)}/s" else "$progress%",
                            fontSize = 10.5.sp,
                            color = AccentCyan,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            // Ultra-clean Douyin Right Action Rail (minimal, zero stacked chunky grey circles)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = 30.dp)
                    .graphicsLayer { alpha = captionAlpha },
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Avatar + signature floating red follow badge
                Box(
                    modifier = Modifier.size(width = 48.dp, height = 56.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    DouyinInitialAvatar(
                        name = entry.tweetAccount.ifEmpty { if (entry.isLocal) "本" else if (entry.isNas) "N" else "X" },
                        size = 46.dp,
                        showRing = true,
                        modifier = Modifier.bounceClickable(
                            enabled = FormatUtils.safeHttpUrl(entry.authorUrl) != null,
                        ) { openExternalUrl(context, entry.authorUrl) },
                    )
                    if (isRemote && entry.tweetAccount.isNotEmpty()) {
                        val badgeColor by animateColorAsState(
                            targetValue = if (followed) Success else Accent,
                            animationSpec = tween(220),
                            label = "followBadgeColor",
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(badgeColor)
                                .border(1.5.dp, PlayerBg, CircleShape)
                                .bounceClickable(pressedScale = 0.8f) {
                                    vm.setAuthorRelation(
                                        entry.tweetAccount,
                                        if (followed) AuthorRelation.NONE else AuthorRelation.FOLLOW,
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(if (followed) R.drawable.ic_dy_check_bold else R.drawable.ic_dy_plus_bold),
                                contentDescription = if (followed) "已关注" else "关注",
                                tint = PureWhite,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }

                // Heart (interactive local burst like + displays API favorite count)
                val heartScale by animateFloatAsState(
                    targetValue = if (isLiked) 1.18f else 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                    label = "heartScale",
                )
                DouyinRailIcon(
                    label = FormatUtils.likeLabel(entry.favorite, isLiked),
                    onClick = {
                        vm.likes.toggle(entry)
                        if (!isLiked) spawnHeart(Offset(playerWidthPx * 0.5f, playerHeightPx * 0.44f))
                    },
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_dy_heart_filled),
                        contentDescription = if (isLiked) "取消点赞" else "点赞",
                        tint = if (isLiked) Accent else PureWhite.copy(alpha = 0.94f),
                        modifier = Modifier
                            .size(31.dp)
                            .graphicsLayer {
                                scaleX = heartScale
                                scaleY = heartScale
                            },
                    )
                }

                // Views (only when present)
                if (entry.pv != null && entry.pv > 0L) {
                    DouyinRailIcon(
                        label = FormatUtils.fmtCount(entry.pv),
                        enabled = false,
                        onClick = {},
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_eye),
                            contentDescription = "播放量",
                            tint = PureWhite.copy(alpha = 0.92f),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                // Comments (only when present)
                if (entry.commentCount != null && entry.commentCount > 0L) {
                    DouyinRailIcon(
                        label = FormatUtils.fmtCount(entry.commentCount),
                        enabled = false,
                        onClick = {},
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_comment_filled),
                            contentDescription = "评论",
                            tint = PureWhite.copy(alpha = 0.94f),
                            modifier = Modifier.size(27.dp),
                        )
                    }
                }

                // Download button with animated circular progress ring (remote)
                if (isRemote) {
                    val dlLabel = when {
                        isDownloading && progress != null -> "$progress%"
                        isDownloading -> "下载中"
                        isDownloaded -> "已下载"
                        else -> "下载"
                    }
                    DouyinRailIcon(
                        label = dlLabel,
                        enabled = entry.src.isNotBlank() && !isDownloaded,
                        onClick = { vm.downloadSingle(entry) },
                    ) {
                        Box(
                            modifier = Modifier.size(40.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isDownloading) {
                                Canvas(Modifier.fillMaxSize()) {
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.18f),
                                        style = Stroke(width = 2.6.dp.toPx()),
                                    )
                                    val sweep = ((progress ?: 15) / 100f) * 360f
                                    drawArc(
                                        brush = DouyinGradients.neon,
                                        startAngle = -90f,
                                        sweepAngle = sweep,
                                        useCenter = false,
                                        style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round),
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isDownloaded) Brush.linearGradient(listOf(Success, Color(0xFF00B87A)))
                                            else DouyinGradients.brand,
                                        ),
                                )
                            }
                            Icon(
                                painter = painterResource(if (isDownloaded) R.drawable.ic_dy_check_bold else R.drawable.ic_dy_download),
                                contentDescription = "下载",
                                tint = PureWhite,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Local quick actions
                if (entry.isLocal) {
                    DouyinRailIcon(
                        label = "截封面",
                        onClick = { vm.captureLocalCover(entry.id, entry.src, positionMs) },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_camera),
                            contentDescription = "截封面",
                            tint = PureWhite.copy(alpha = 0.94f),
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    DouyinRailIcon(
                        label = "删除",
                        onClick = { showDeleteConfirm = entry },
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_dy_delete),
                            contentDescription = "删除",
                            tint = AccentSoft,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }

                // More button opening sleek Douyin bottom sheet
                DouyinRailIcon(
                    label = "更多",
                    onClick = { showMoreSheet = true },
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_dy_more),
                        contentDescription = "更多操作",
                        tint = PureWhite.copy(alpha = 0.94f),
                        modifier = Modifier.size(28.dp),
                    )
                }

                // Spinning Vinyl Disc (Douyin signature!)
                DouyinVinylDisc(
                    label = entry.tweetAccount.ifEmpty { entry.id },
                    coverModel = posterModel(entry.poster),
                    isPlaying = isPlaying && !isBuffering && renderedMediaId == entry.id,
                    size = 44.dp,
                )
            }

            // Signature Douyin Ultra-Thin Animated Seekbar
            val safeDuration = durationMs.coerceAtLeast(1L)
            val displayFraction = if (isSeeking) {
                seekFraction
            } else {
                (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Big floating time preview pill while scrubbing
                AnimatedVisibility(
                    visible = isSeeking,
                    enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.88f),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.88f),
                ) {
                    Row(
                        modifier = Modifier
                            .padding(bottom = 14.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            FormatUtils.fmtDurationMs((seekFraction * safeDuration).toLong()),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = PureWhite,
                        )
                        Text(
                            "  /  ${FormatUtils.fmtDurationMs(durationMs)}",
                            fontSize = 14.sp,
                            color = PureWhite.copy(alpha = 0.55f),
                        )
                    }
                }

                DouyinThinSeekbar(
                    fraction = displayFraction,
                    isSeeking = isSeeking,
                    onSeekStart = { f ->
                        isSeeking = true
                        seekFraction = f
                    },
                    onSeekChange = { f ->
                        seekFraction = f
                    },
                    onSeekEnd = {
                        val target = (seekFraction * safeDuration).toLong()
                        exoPlayer.seekTo(target)
                        positionMs = target
                        isSeeking = false
                    },
                )
            }

            // Sleek translucent Douyin More Action Sheet
            if (showMoreSheet) {
                ModalBottomSheet(
                    onDismissRequest = { showMoreSheet = false },
                    containerColor = Color(0xF514141C),
                    dragHandle = {
                        Box(
                            modifier = Modifier
                                .padding(top = 10.dp, bottom = 6.dp)
                                .width(36.dp)
                                .height(4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.22f)),
                        )
                    },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            entry.title.ifEmpty { "@${entry.tweetAccount.ifEmpty { entry.id }}" },
                            fontSize = 13.sp,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SheetActionTile(
                                iconRes = R.drawable.ic_dy_speed,
                                label = "倍速 ${vm.playerPrefs.playbackRate}x",
                                active = vm.playerPrefs.playbackRate != 1f,
                                onClick = { vm.cyclePlayerRate() },
                                modifier = Modifier.weight(1f),
                            )
                            SheetActionTile(
                                iconRes = R.drawable.ic_dy_loop,
                                label = if (vm.playerPrefs.loop) "单曲循环" else "顺序播放",
                                active = vm.playerPrefs.loop,
                                onClick = { vm.togglePlayerLoop() },
                                modifier = Modifier.weight(1f),
                            )
                            SheetActionTile(
                                iconRes = R.drawable.ic_dy_rotate,
                                label = if (isLandscape) "切回竖屏" else "横屏观看",
                                active = isLandscape,
                                onClick = {
                                    showMoreSheet = false
                                    toggleLandscape()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            SheetActionTile(
                                iconRes = if (vm.playerPrefs.muted) R.drawable.ic_dy_volume_off else R.drawable.ic_dy_volume_on,
                                label = if (vm.playerPrefs.muted) "已静音" else "声音开",
                                active = !vm.playerPrefs.muted,
                                onClick = { vm.togglePlayerMuted() },
                                modifier = Modifier.weight(1f),
                            )
                        }

                        if (isRemote) {
                            // A saved like may no longer be in the current feed.
                            val feedItem = vm.items.find { it.id == entry.id }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (FormatUtils.safeHttpUrl(entry.tweetUrl) != null) {
                                    SheetActionTile(
                                        iconRes = R.drawable.ic_dy_share_fill,
                                        label = "打开原帖",
                                        onClick = {
                                            showMoreSheet = false
                                            openExternalUrl(context, entry.tweetUrl)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                } else if (feedItem != null && entry.urlCd.isNotEmpty()) {
                                    SheetActionTile(
                                        iconRes = R.drawable.ic_dy_share_out,
                                        label = if (isResolving) "获取中…" else "获取来源",
                                        onClick = {
                                            if (!isResolving) vm.resolveSource(feedItem)
                                            showMoreSheet = false
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (feedItem != null) {
                                    SheetActionTile(
                                        iconRes = R.drawable.ic_dy_close,
                                        label = if (feedItem.ignored) "取消忽略" else "忽略视频",
                                        onClick = {
                                            showMoreSheet = false
                                            vm.toggleIgnore(feedItem)
                                            if (!feedItem.ignored && pagerState.currentPage < videos.size - 1) {
                                                scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (entry.tweetAccount.isNotEmpty()) {
                                    SheetActionTile(
                                        iconRes = R.drawable.ic_dy_block,
                                        label = if (blocked) "取消屏蔽" else "屏蔽作者",
                                        active = blocked,
                                        onClick = {
                                            vm.setAuthorRelation(
                                                entry.tweetAccount,
                                                if (blocked) AuthorRelation.NONE else AuthorRelation.BLOCK,
                                            )
                                            showMoreSheet = false
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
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
private fun DouyinRailIcon(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.bounceClickable(enabled = enabled, pressedScale = 0.84f, onClick = onClick),
    ) {
        icon()
        Text(
            label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = PureWhite.copy(alpha = if (enabled) 0.94f else 0.7f),
            maxLines = 1,
        )
    }
}

@Composable
private fun DouyinThinSeekbar(
    fraction: Float,
    isSeeking: Boolean,
    onSeekStart: (Float) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekEnd: () -> Unit,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val trackHeight by animateDpAsState(
        targetValue = if (isSeeking) 5.5.dp else 2.2.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "seekHeight",
    )
    val thumbRadius by animateDpAsState(
        targetValue = if (isSeeking) 7.dp else 0.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "seekThumb",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .padding(horizontal = 12.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1).toFloat() }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val f = (offset.x / widthPx).coerceIn(0f, 1f)
                    onSeekStart(f)
                    onSeekEnd()
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        onSeekStart((offset.x / widthPx).coerceIn(0f, 1f))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        onSeekChange((change.position.x / widthPx).coerceIn(0f, 1f))
                    },
                    onDragEnd = { onSeekEnd() },
                    onDragCancel = { onSeekEnd() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp),
        ) {
            val h = trackHeight.toPx()
            val cy = size.height / 2f
            val clamped = fraction.coerceIn(0f, 1f)
            val fillW = size.width * clamped

            drawRoundRect(
                color = Color.White.copy(alpha = if (isSeeking) 0.28f else 0.20f),
                topLeft = Offset(0f, cy - h / 2f),
                size = Size(size.width, h),
                cornerRadius = CornerRadius(h / 2f, h / 2f),
            )
            if (fillW > 0f) {
                drawRoundRect(
                    brush = DouyinGradients.progress,
                    topLeft = Offset(0f, cy - h / 2f),
                    size = Size(fillW, h),
                    cornerRadius = CornerRadius(h / 2f, h / 2f),
                )
            }
            val r = thumbRadius.toPx()
            if (r > 0.5f) {
                drawCircle(
                    color = Accent.copy(alpha = 0.35f),
                    radius = r * 1.55f,
                    center = Offset(fillW, cy),
                )
                drawCircle(
                    color = PureWhite,
                    radius = r,
                    center = Offset(fillW, cy),
                )
            }
        }
    }
}

@Composable
private fun SheetActionTile(
    @DrawableRes iconRes: Int,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) Accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f))
            .border(
                0.7.dp,
                if (active) Accent.copy(alpha = 0.55f) else Color.Transparent,
                RoundedCornerShape(14.dp),
            )
            .bounceClickable(pressedScale = 0.92f, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = label,
            tint = if (active) AccentSoft else PureWhite,
            modifier = Modifier.size(21.dp),
        )
        Text(
            label,
            fontSize = 11.sp,
            color = if (active) PureWhite else TextSecondary,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun VideoEntry.toPlayerMediaItem(): ExoMediaItem = ExoMediaItem.Builder()
    .setUri(src)
    .setMediaId(id)
    .apply { if (isNas) setCustomCacheKey(id) }
    .build()
