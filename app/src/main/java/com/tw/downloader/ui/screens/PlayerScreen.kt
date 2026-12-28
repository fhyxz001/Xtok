package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.ui.components.HeartBurst
import com.tw.downloader.ui.components.HeartBurstItem
import com.tw.downloader.ui.components.posterShape
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.random.Random

@androidx.annotation.OptIn(UnstableApi::class)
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
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    if (videos.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val pager = rememberPagerState(initialPage = initialIndex.coerceIn(videos.indices)) { videos.size }
    // Only switch once a swipe commits. An aborted drag must not restart the video or change its progress.
    val page = pager.settledPage.coerceIn(videos.indices)
    val entry = videos[page]
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var forcedLandscape by remember { mutableStateOf(false) }
    var clean by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var boosting by remember { mutableStateOf(false) }
    var requested by remember(entry.src) { mutableStateOf(true) }
    var rendered by remember { mutableStateOf<String?>(null) }
    var ended by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var slow by remember { mutableStateOf(false) }
    var resumeHint by remember { mutableStateOf("") }
    val bursts = remember { mutableStateListOf<HeartBurst>() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var visible by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }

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

    val view = LocalView.current
    DisposableEffect(activity, view, clean || landscape) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = controller?.systemBarsBehavior
        if (clean || landscape) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (previous != null) controller.systemBarsBehavior = previous
        }
    }
    DisposableEffect(activity) {
        val original = activity?.requestedOrientation
        onDispose { if (original != null) activity.requestedOrientation = original }
    }
    val resumeOnStart by rememberUpdatedState { requested && panel == null }
    DisposableEffect(lifecycle, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    visible = false
                    // A stopped activity may not recompose until the next frame after foregrounding.
                    exoPlayer.pause()
                }
                Lifecycle.Event.ON_START -> {
                    visible = true
                    exoPlayer.playWhenReady = resumeOnStart()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val currentVideo by rememberUpdatedState(entry)
    val latestMetadata = remember(entry.src) { mutableStateOf(entry) }
    SideEffect { latestMetadata.value = entry }
    val cancelPlay by rememberUpdatedState { requested = false }
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { rendered = exoPlayer.currentMediaItem?.mediaId }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                ended = if (state == Player.STATE_ENDED) exoPlayer.currentMediaItem?.mediaId else null
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) cancelPlay()
            }
            override fun onPlayerError(failure: PlaybackException) {
                error = when (failure.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接失败，请检查网络后重试"
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "文件不存在或已被移动"
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "设备不支持此视频格式"
                    else -> "无法播放此视频（${failure.errorCode}）"
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener); exoPlayer.release() }
    }
    // Record the outgoing item before the next LaunchedEffect replaces the player's media.
    DisposableEffect(exoPlayer, entry.id, entry.src) {
        onDispose {
            val available = !entry.isLocal || vm.localItems.any { it.uri == entry.src }
            if (available && rendered == entry.id && exoPlayer.currentMediaItem?.mediaId == entry.id) {
                val duration = exoPlayer.duration.takeIf { it > 0 } ?: ((entry.durationSec ?: 0) * 1000)
                vm.playbackHistory.rememberPosition(latestMetadata.value, exoPlayer.currentPosition, duration)
            }
        }
    }
    LaunchedEffect(exoPlayer, entry.id, entry.src) {
        rendered = null
        ended = null
        error = ""
        boosting = false
        val resume = vm.playbackHistory.find(entry)?.resumeMs ?: 0L
        exoPlayer.setMediaItem(entry.toPlayerMediaItem(), resume)
        exoPlayer.prepare()
        resumeHint = if (resume > 0) "已续播至 ${FormatUtils.fmtDurationMs(resume)}" else ""
    }
    LaunchedEffect(exoPlayer, entry.src, visible, requested, panel) {
        exoPlayer.playWhenReady = visible && requested && panel == null
    }
    LaunchedEffect(exoPlayer, vm.playerPrefs, boosting) {
        exoPlayer.volume = if (vm.playerPrefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (vm.playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(if (boosting) 2f else vm.playerPrefs.playbackRate)
    }
    LaunchedEffect(page, videos.size) {
        if (!entry.isLocal && !entry.isNas && page >= videos.size - 4) onNeedMore()
        if (playbackFactory == null) {
            val neighbors = listOfNotNull(videos.getOrNull(page + 1), videos.getOrNull(page - 1), videos.getOrNull(page + 2))
                .filter { !it.isLocal && !it.isNas }.map { it.src }
            if (neighbors.isNotEmpty()) vm.prefetchVideoHeads(neighbors)
        }
    }
    LaunchedEffect(ended, visible, panel, videos.size, vm.playerPrefs.loop, page) {
        if (ended != entry.id || !visible || panel != null || pager.isScrollInProgress) return@LaunchedEffect
        if (vm.playerPrefs.loop) exoPlayer.seekTo(0L)
        else if (page < videos.lastIndex) pager.animateScrollToPage(page + 1)
    }
    DisposableEffect(view, visible, requested, panel, ended, error) {
        val previous = view.keepScreenOn
        view.keepScreenOn = visible && requested && panel == null && ended == null && error.isBlank()
        onDispose { view.keepScreenOn = previous }
    }
    LaunchedEffect(entry.src, buffering, rendered, error) {
        slow = false
        if (error.isEmpty() && (buffering || rendered != entry.id)) { delay(500); slow = true }
    }
    LaunchedEffect(entry.src, rendered, resumeHint) {
        if (rendered == entry.id && resumeHint.isNotEmpty()) { delay(1800); resumeHint = "" }
    }

    fun rotate() {
        forcedLandscape = !landscape
        activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    fun back() {
        when {
            panel != null -> panel = null
            clean -> clean = false
            landscape && forcedLandscape -> rotate()
            else -> onBack()
        }
    }
    BackHandler { back() }
    fun togglePlay() {
        when {
            error.isNotEmpty() -> { error = ""; exoPlayer.prepare(); requested = true }
            exoPlayer.playbackState == Player.STATE_ENDED -> { exoPlayer.seekTo(0); requested = true }
            else -> requested = !requested
        }
    }
    val tap by rememberUpdatedState { if (clean) clean = false else togglePlay() }
    val playing = requested && ended != entry.id && error.isEmpty()
    val canBoost by rememberUpdatedState(playing && panel == null)
    Box(Modifier.fillMaxSize().background(PlayerBg)) {
        // Keep one TextureView alive while changing pages, even while the next poster is covering it.
        AndroidView(modifier = Modifier.fillMaxSize().graphicsLayer {
            translationY = (page - pager.currentPage - pager.currentPageOffsetFraction) * size.height
        }, factory = { ctx ->
            LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView
        }, update = { if (it.player !== exoPlayer) it.player = exoPlayer })
        VerticalPager(state = pager, beyondViewportPageCount = 1,
            flingBehavior = PagerDefaults.flingBehavior(state = pager, pagerSnapDistance = PagerSnapDistance.atMost(1),
                snapAnimationSpec = tween(200, easing = FastOutSlowInEasing), snapPositionalThreshold = .18f),
            modifier = Modifier.fillMaxSize()) { index ->
            val video = videos.getOrNull(index) ?: return@VerticalPager
            val active = page == index
            val ready = active && rendered == video.id && error.isEmpty()
            Box(Modifier.fillMaxSize().background(if (ready) Color.Transparent else PlayerBg)
                .pointerInput(video.src, active) {
                    if (!active) return@pointerInput
                    detectTapGestures(
                        onPress = { try { tryAwaitRelease() } finally { boosting = false } },
                        onLongPress = { if (canBoost) boosting = true },
                        onTap = { tap() },
                        onDoubleTap = { point: Offset ->
                            vm.likes.setLiked(currentVideo, true)
                            bursts.add(HeartBurst(System.nanoTime(), point.x, point.y, Random.nextFloat() * 30f - 15f, Heart))
                        },
                    )
                }, contentAlignment = Alignment.Center) {
                if (!ready && video.poster.isNotBlank()) AsyncImage(
                    if (video.poster.startsWith('/')) File(video.poster) else video.poster, null,
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        bursts.forEach { burst -> key(burst.id) { HeartBurstItem(burst) { id -> bursts.removeAll { it.id == id } } } }
        when {
            error.isNotBlank() -> Column(Modifier.align(Alignment.Center).padding(24.dp).background(Surface, posterShape).padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error, color = TextPrimary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Button(onClick = ::togglePlay) { Text("重新播放") }
            }
            slow -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), strokeWidth = 3.dp)
            !playing -> Box(Modifier.align(Alignment.Center).size(64.dp).background(Color.Black.copy(.5f), CircleShape), Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, "播放", tint = PureWhite, modifier = Modifier.size(42.dp))
            }
        }
        AnimatedVisibility(visible = !clean && !boosting, enter = fadeIn(tween(140)), exit = fadeOut(tween(140))) {
            PlayerControls(exoPlayer, entry, page, videos.size, vm, landscape, playing, ::back, ::rotate,
                onPanel = { panel = it }, onPlay = ::togglePlay, onLike = { vm.likes.toggle(entry) })
        }
        if (boosting || (resumeHint.isNotEmpty() && rendered == entry.id && !clean)) {
            Text(if (boosting) "快进中  2×" else resumeHint, style = MaterialTheme.typography.labelLarge, color = PureWhite,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 66.dp)
                    .background(Color.Black.copy(.7f), CircleShape).padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
    val close = { panel = null }
    when (panel) {
        PlayerPanel.QUEUE -> QueueSheet(videos, page, close) { index ->
            panel = null
            if (index != page) scope.launch { pager.scrollToPage(index) }
        }
        PlayerPanel.SPEED -> SpeedSheet(vm, close)
        PlayerPanel.MORE -> MoreSheet(entry, vm, close, onClear = { panel = null; clean = true },
            onCapture = { vm.captureLocalCover(entry.id, entry.src, exoPlayer.currentPosition); panel = null },
            onDelete = { panel = PlayerPanel.DELETE },
            onSkip = { if (page < videos.lastIndex) scope.launch { pager.animateScrollToPage(page + 1) } else onBack() })
        PlayerPanel.DELETE -> AlertDialog(onDismissRequest = close, title = { Text("删除本地视频？") },
            text = { Text("将从设备删除「${entry.title.take(48)}」，此操作无法撤销。") },
            confirmButton = { TextButton(onClick = {
                vm.localItems.find { it.uri == entry.src }?.let { vm.deleteLocalItems(listOf(it)) }
                panel = null
            }) { Text("删除", color = Error) } },
            dismissButton = { TextButton(onClick = close) { Text("取消") } })
        null -> Unit
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun VideoEntry.toPlayerMediaItem(): ExoMediaItem = ExoMediaItem.Builder()
    .setUri(src)
    .setMediaId(id)
    .apply { if (isNas) setCustomCacheKey(id) }
    .build()
