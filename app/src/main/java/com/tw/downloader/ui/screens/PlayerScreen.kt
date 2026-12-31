package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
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
import androidx.compose.material.icons.rounded.LockOpen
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
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.tw.downloader.R
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasPlayback
import com.tw.downloader.data.nas.sourceKey
import com.tw.downloader.data.model.PlayMode
import com.tw.downloader.data.model.VideoFit
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.viewmodel.WatchClock
import com.tw.downloader.viewmodel.HomeTimeline
import kotlinx.coroutines.CancellationException
import com.tw.downloader.data.player.PlaybackRequest
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.ui.components.HeartBurst
import com.tw.downloader.ui.components.HeartBurstItem
import com.tw.downloader.ui.components.posterShape
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.io.File
import kotlin.random.Random

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PlayerScreen(
    videos: List<VideoEntry>,
    initialIndex: Int,
    vm: WaterfallViewModel,
    nasConnections: List<NasConnection> = emptyList(),
    offlineUri: suspend (VideoEntry) -> String? = { null },
    shuffled: Boolean = false,
    idolQueue: Boolean = false,
    home: HomeChrome? = null,
    onBack: () -> Unit,
    onNeedMore: () -> Unit = {},
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val inPip = (activity as? com.tw.downloader.MainActivity)?.inPip == true
    var display by remember { mutableStateOf<android.view.Display?>(null) }
    val scope = rememberCoroutineScope()
    if (videos.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val pager = rememberPagerState(initialPage = initialIndex.coerceIn(videos.indices)) { videos.size }
    // Only switch once a swipe commits. An aborted drag must not restart the video or change its progress.
    val page = pager.settledPage.coerceIn(videos.indices)
    val entry = videos[page]
    val timeline = home?.feed?.timeline
    val generation = timeline?.generation
    val restored = remember(entry.likeKey, entry.src) { timeline?.playback?.takeIf { it.id == entry.id } }
    SideEffect {
        timeline?.currentId = entry.id
        timeline?.playback = null
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // The shuffled queue is already randomized. Walk it once without changing the global preference.
    var playShuffled by remember { mutableStateOf(shuffled) }
    val prefs = vm.playerPrefs
    val mode = if (playShuffled) PlayMode.ORDERED else prefs.mode
    val privateMode = vm.playbackHistory.incognito
    val fit = if (landscape) prefs.landscapeFit else prefs.portraitFit
    val transform = remember(entry.src, landscape, fit, prefs.zoomGesture) { VideoTransform() }
    var request by remember(entry.likeKey, entry.src) { mutableStateOf(PlaybackRequest()) }
    var playingDownload by remember(request) { mutableStateOf(false) }
    var prepared by remember(request) { mutableStateOf(false) }
    val scrolling = pager.isScrollInProgress
    var forcedLandscape by remember { mutableStateOf(false) }
    var clean by remember { mutableStateOf(false) }
    var locked by remember(landscape) { mutableStateOf(false) }
    val inputLocked = locked && landscape && !inPip
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var boosting by remember { mutableStateOf(false) }
    var requested by remember(entry.likeKey, entry.src) { mutableStateOf(restored?.playing ?: true) }
    val latestRequested by rememberUpdatedState(requested)
    var rendered by remember { mutableStateOf<String?>(null) }
    var ended by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var expiredUrl by remember { mutableStateOf<String?>(null) }
    var slow by remember { mutableStateOf(false) }
    var stalled by remember { mutableStateOf(false) }
    var transientError by remember { mutableStateOf(false) }
    var retried by remember(entry.likeKey, entry.src) { mutableStateOf(false) }
    var canRestart by remember { mutableStateOf(false) }
    var resumeHint by remember { mutableStateOf("") }
    val bursts = remember { mutableStateListOf<HeartBurst>() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var visible by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }

    val playbackClient = remember(vm.proxyConfig) { vm.repo.getPlaybackClient() }
    // A mixed queue may change transport on every swipe. Never reuse an authenticated NAS
    // factory for a public URL or even for another NAS connection.
    val hosted = entry.provider == XTOK_NAS_SOURCE
    val hostedFactory = remember(entry.src, entry.id, hosted, vm.nasDownloads.connectionVersion) {
        if (hosted) vm.nasDownloads.playbackClient(entry)?.let { OkHttpDataSource.Factory(it) } else null
    }
    val playbackFactory = remember(entry.isNas, entry.nasSourceKey, nasConnections, privateMode, hostedFactory) {
        if (hostedFactory != null) hostedFactory else if (!entry.isNas) null else nasConnections.firstOrNull { it.sourceKey() == entry.nasSourceKey && !it.needsPassword }
            ?.let { NasPlayback.createDataSourceFactory(context, it, privateMode) }
    }
    val exoPlayer = remember(playbackClient, playbackFactory, privateMode) {
        val cacheFactory: DataSource.Factory =
            playbackFactory ?: VideoCacheManager.playbackFactory(context, playbackClient, privateMode)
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
                repeatMode = if (mode == PlayMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = if (vm.playerPrefs.muted) 0f else 1f
                setPlaybackSpeed(vm.playerPrefs.playbackRate)
            }
    }

    val cast = display
    if (activity != null && cast != null) CastSurface(activity, cast, exoPlayer) {
        display = null; vm.showToast("投屏已断开")
    }
    val view = LocalView.current
    DisposableEffect(activity, view, clean || landscape) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = controller?.systemBarsBehavior
        val lightStatus = controller?.isAppearanceLightStatusBars
        val lightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        if (clean || landscape) {
            controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (previous != null) controller.systemBarsBehavior = previous
            if (lightStatus != null) controller.isAppearanceLightStatusBars = lightStatus
            if (lightNav != null) controller.isAppearanceLightNavigationBars = lightNav
        }
    }
    DisposableEffect(activity) {
        val original = activity?.requestedOrientation
        val brightness = activity?.window?.attributes?.screenBrightness
        onDispose {
            vm.stopPrefetch()
            if (original != null) activity.requestedOrientation = original
            if (brightness != null) activity.window.attributes = activity.window.attributes.apply { screenBrightness = brightness }
        }
    }
    val immersive = clean || landscape || inPip
    DisposableEffect(immersive) {
        home?.fullscreen?.invoke(immersive)
        onDispose { home?.fullscreen?.invoke(false) }
    }
    val homePaused = home?.paused == true
    val resumeOnStart by rememberUpdatedState { prepared && requested && panel == null && !homePaused }
    DisposableEffect(lifecycle, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    display = null
                    visible = false
                    vm.stopPrefetch()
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
    val clock = remember(exoPlayer, entry.likeKey, entry.src) { WatchClock(SystemClock::elapsedRealtime) }
    val currentClock by rememberUpdatedState(clock)
    val fallback by rememberUpdatedState {
        if (playingDownload && exoPlayer.currentMediaItem?.mediaId == entry.likeKey) {
            request = PlaybackRequest(onlineOnly = true, positionMs = exoPlayer.currentPosition)
            vm.showToast("本地文件无法播放，已切换到在线")
            true
        } else false
    }
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = exoPlayer.currentMediaItem?.mediaId
                if (rendered == currentVideo.likeKey) {
                    currentClock.playing(exoPlayer.isPlaying)
                    val key = currentVideo.likeKey
                    if (!privateMode && key in vm.library.state.unavailable) vm.library.update { it.availability(key, false) }
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (idolQueue && state == Player.STATE_READY && exoPlayer.currentMediaItem?.mediaId == currentVideo.likeKey) {
                    vm.discovery.itemReady(currentVideo.src, exoPlayer.duration)
                }
                ended = if (state == Player.STATE_ENDED) exoPlayer.currentMediaItem?.mediaId else null
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) cancelPlay()
            }
            override fun onPlayerError(failure: PlaybackException) {
                val key = currentVideo.likeKey
                if (exoPlayer.currentMediaItem?.mediaId != key || fallback()) return
                val status = generateSequence<Throwable>(failure) { it.cause }
                    .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode
                val missing = failure.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND || status == 404 || status == 410
                transientError = !currentVideo.isLocal && (failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || status in listOf(502, 503, 504))
                if (idolQueue && missing && exoPlayer.currentMediaItem?.mediaId == key) {
                    vm.discovery.itemMissing(currentVideo.src)
                    expiredUrl = currentVideo.src
                }
                if (!privateMode && missing && exoPlayer.currentMediaItem?.mediaId == key) {
                    vm.library.update { it.availability(key, true) }
                }
                error = when {
                    status == 401 || status == 403 -> if (currentVideo.isNas) "无权访问，请检查 NAS 账号和目录权限" else "播放链接已失效或无权访问"
                    missing && currentVideo.isLocal -> "文件已移动或删除，请重新扫描本地目录"
                    missing && currentVideo.isNas -> "找不到 NAS 文件，请检查源目录"
                    missing -> "视频已下架或链接失效"
                    status == 429 -> "访问过于频繁，请稍后再试"
                    transientError -> if (currentVideo.isNas) "无法连接 NAS，请检查网络或服务器" else "网络连接失败，请检查网络或代理"
                    failure.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "设备不支持此视频格式"
                    failure.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "读取权限不足，请重新授权文件夹"
                    else -> "无法播放此视频（${failure.errorCode}）"
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            // Persist this channel's exact position even for short clips not yet in watch history.
            if (timeline != null && timeline.generation == generation &&
                exoPlayer.currentMediaItem?.mediaId == currentVideo.likeKey) {
                val position = if (exoPlayer.playbackState == Player.STATE_ENDED) 0L else exoPlayer.currentPosition.coerceAtLeast(0L)
                timeline.playback = HomeTimeline.Playback(currentVideo.id, position, latestRequested)
            }
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }
    // Count only actual playback, never the saved offset, a drag or time spent buffering.
    fun checkpoint(completed: Boolean = false) {
        if (privateMode || clock.elapsedMs < 2_000 || exoPlayer.currentMediaItem?.mediaId != entry.likeKey) return
        if (entry.isLocal && vm.localItems.none { it.uri == entry.src }) return
        val duration = exoPlayer.duration.takeIf { it > 0 } ?: ((entry.durationSec ?: 0) * 1000)
        val position = if (completed && duration > 0L) duration else exoPlayer.currentPosition
        vm.playbackHistory.rememberPosition(latestMetadata.value, position, duration, clock.elapsedMs)
    }
    DisposableEffect(clock) {
        var finished = false
        fun completed() {
            if (!privateMode && !finished && clock.elapsedMs >= 2_000) {
                finished = true
                vm.recommendations.signal(latestMetadata.value, 3, completed = true)
            }
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val active = isPlaying && rendered == entry.likeKey && exoPlayer.currentMediaItem?.mediaId == entry.likeKey
                clock.playing(active)
                if (!active) checkpoint()
            }
            override fun onMediaItemTransition(mediaItem: ExoMediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) { completed(); checkpoint(completed = true) }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) completed()
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            clock.playing(false)
            if (!privateMode && !finished && clock.elapsedMs in 1..1999) vm.recommendations.signal(latestMetadata.value, -2)
            checkpoint()
        }
    }
    LaunchedEffect(clock, visible, privateMode) {
        if (!visible || privateMode) return@LaunchedEffect
        var lastSave = -8_000L
        while (true) {
            delay(1_000)
            if (exoPlayer.isPlaying && clock.elapsedMs >= lastSave + 10_000) {
                checkpoint()
                lastSave = clock.elapsedMs
            }
        }
    }
    LaunchedEffect(exoPlayer, request) {
        prepared = false
        expiredUrl = null
        exoPlayer.pause()
        rendered = null
        ended = null
        error = ""
        transientError = false
        boosting = false
        resumeHint = ""
        canRestart = false
        // An active channel or a source switch is not a new viewing session.
        val resume = request.positionMs ?: restored?.positionMs
            ?: vm.playbackHistory.find(entry)?.resumePosition(prefs.resumePolicy) ?: 0L
        if (request.positionMs == null) {
            // Let another fling cancel this page before doing a disk lookup or creating a decoder.
            if (page != initialIndex) delay(70)
            snapshotFlow { pager.isScrollInProgress }.first { !it }
        }
        val uri = try {
            val offline = if (entry.isNas && !request.onlineOnly) offlineUri(entry) else null
            if (entry.isNas && playbackFactory == null && offline == null) {
                error = "原 NAS 连接不可用，请检查连接或密码"
                return@LaunchedEffect
            }
            if (hosted && hostedFactory == null) {
                error = "NAS 下载连接已变更，请从下载中心重新打开"
                return@LaunchedEffect
            }
            if (hosted) entry.src else offline ?: request.resolve(entry, vm::localSource)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "读取播放来源失败，请检查文件或访问权限"
            return@LaunchedEffect
        }
        if (pager.settledPage.coerceIn(videos.indices) != page) return@LaunchedEffect
        playingDownload = uri != entry.src
        try {
            exoPlayer.setMediaItem(entry.toPlayerMediaItem(uri), resume)
            exoPlayer.prepare()
        } catch (_: RuntimeException) {
            error = "无法打开播放来源，请重试或切换视频"
            return@LaunchedEffect
        }
        prepared = true
        exoPlayer.playWhenReady = visible && requested && panel == null && !homePaused
        canRestart = resume > 0 && request.positionMs == null
        resumeHint = listOfNotNull(
            if (hosted) "NAS 播放" else if (uri != entry.src) "本地播放" else if (privateMode) "无痕播放" else null,
            if (canRestart) "已续播至 " + FormatUtils.fmtDurationMs(resume) else null,
        ).joinToString(" · ")
    }
    LaunchedEffect(exoPlayer, entry.src, visible, requested, panel, prepared, homePaused) {
        exoPlayer.playWhenReady = prepared && visible && requested && panel == null && !homePaused
    }
    LaunchedEffect(exoPlayer, prefs, mode, boosting) {
        exoPlayer.volume = if (prefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (mode == PlayMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(if (boosting) prefs.holdSpeed else prefs.playbackRate)
    }
    LaunchedEffect(page, videos.size) {
        if (!entry.isLocal && !entry.isNas && page >= videos.size - 4) onNeedMore()
    }
    val nextPage = remember(page, videos.size, mode) { mode.next(page, videos.size) }
    LaunchedEffect(expiredUrl, visible, panel, page) {
        if (expiredUrl != entry.src || !visible || panel != null) return@LaunchedEffect
        snapshotFlow { pager.isScrollInProgress }.first { !it }
        val next = (page + 1 until videos.size).firstOrNull { videos[it].src !in vm.discovery.unavailable }
        if (next != null && pager.settledPage == page) pager.scrollToPage(next)
    }
    LaunchedEffect(entry.src, videos.size, visible, panel, rendered, scrolling, buffering, error, nextPage, homePaused) {
        vm.stopPrefetch()
        if (!visible || panel != null || homePaused || scrolling || buffering || rendered != entry.likeKey || error.isNotEmpty() ||
            privateMode || hosted || entry.isLocal || (entry.isNas && playingDownload)) return@LaunchedEffect
        delay(450)
        val indices = listOfNotNull(nextPage) + (page + 1..page + 4)
        val neighbors = indices.distinct().filter { it != page }.mapNotNull { videos.getOrNull(it) }
        vm.prefetchVideos(neighbors.filter { it.nasSourceKey == entry.nasSourceKey }, playbackFactory)
    }
    LaunchedEffect(ended, visible, panel, nextPage, page, requested, homePaused) {
        if (ended != entry.likeKey || !visible || panel != null || homePaused || !requested) return@LaunchedEffect
        // Do not key this effect on scrolling: the animation would cancel itself on its first frame.
        snapshotFlow { pager.isScrollInProgress }.first { !it }
        if (pager.settledPage != page) return@LaunchedEffect
        when (nextPage) {
            null -> Unit
            page -> exoPlayer.seekTo(0L)
            page + 1 -> pager.animateScrollToPage(nextPage)
            else -> pager.scrollToPage(nextPage)
        }
    }
    DisposableEffect(view, visible, requested, panel, ended, error) {
        val previous = view.keepScreenOn
        view.keepScreenOn = visible && requested && panel == null && ended == null && error.isBlank()
        onDispose { view.keepScreenOn = previous }
    }
    fun retryPlayback() {
        val position = if (prepared && exoPlayer.currentMediaItem?.mediaId == entry.likeKey)
            exoPlayer.currentPosition.coerceAtLeast(0L) else request.positionMs
        requested = true
        request = PlaybackRequest(onlineOnly = request.onlineOnly, positionMs = position)
    }
    val retryPending = transientError && !retried && error.isNotEmpty() && visible && requested && !homePaused && panel == null && !scrolling
    LaunchedEffect(error, stalled) {
        if (error.isNotEmpty() || stalled) locked = false
    }
    LaunchedEffect(entry.src, request, retryPending) {
        if (!retryPending) return@LaunchedEffect
        delay(1_800)
        retried = true
        retryPlayback()
    }
    LaunchedEffect(entry.src, request, buffering, rendered, error, requested, visible, homePaused) {
        slow = false
        stalled = false
        if (visible && requested && !homePaused && error.isEmpty() && (buffering || rendered != entry.likeKey)) {
            delay(500)
            slow = true
            delay(7_500)
            stalled = true
        }
    }
    LaunchedEffect(entry.src, rendered, resumeHint) {
        if (rendered == entry.likeKey && resumeHint.isNotEmpty()) { delay(if (canRestart) 4_000L else 1_800L); resumeHint = "" }
    }

    fun rotate() {
        forcedLandscape = !landscape
        activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    fun back() {
        when {
            inputLocked -> locked = false
            panel != null -> panel = null
            clean -> clean = false
            landscape && forcedLandscape -> rotate()
            else -> onBack()
        }
    }
    BackHandler(enabled = inputLocked || home == null || panel != null || clean || forcedLandscape) { back() }
    fun togglePlay() {
        when {
            error.isNotEmpty() -> retryPlayback()
            exoPlayer.playbackState == Player.STATE_ENDED -> { exoPlayer.seekTo(0); requested = true }
            else -> requested = !requested
        }
    }
    val tap by rememberUpdatedState { if (clean) clean = false else togglePlay() }
    val playing = requested && ended != entry.likeKey && error.isEmpty()
    val canBoost by rememberUpdatedState(playing && panel == null)
    Box(Modifier.fillMaxSize().background(PlayerBg)) {
        // Keep one TextureView alive while changing pages, even while the next poster is covering it.
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationY = (page - pager.currentPage - pager.currentPageOffsetFraction) * size.height
            clip = true
        }, contentAlignment = Alignment.Center) {
            val frame = when (fit) {
                VideoFit.WIDE -> Modifier.aspectRatio(16f / 9f)
                VideoFit.CLASSIC -> Modifier.aspectRatio(4f / 3f)
                else -> Modifier.fillMaxSize()
            }
            AndroidView(modifier = frame.graphicsLayer {
                scaleX = transform.zoom
                scaleY = transform.zoom
                translationX = transform.offset.x
                translationY = transform.offset.y
            }, factory = { ctx ->
                LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView
            }, update = {
                val target = if (cast == null) exoPlayer else null
                if (it.player !== target) it.player = target
                it.resizeMode = when (fit) {
                    VideoFit.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    VideoFit.CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            })
        }
        VerticalPager(state = pager, userScrollEnabled = !inputLocked, beyondViewportPageCount = 1,
            key = if (home == null) null else { index -> videos[index].id },
            flingBehavior = PagerDefaults.flingBehavior(state = pager, pagerSnapDistance = PagerSnapDistance.atMost(1),
                snapAnimationSpec = tween(200, easing = FastOutSlowInEasing), snapPositionalThreshold = .18f),
            modifier = Modifier.fillMaxSize()) { index ->
            val video = videos.getOrNull(index) ?: return@VerticalPager
            val active = page == index
            val ready = active && rendered == video.likeKey && error.isEmpty()
            Box(Modifier.fillMaxSize().background(if (ready) Color.Transparent else PlayerBg)
                .playerGestures(active && prepared && !inputLocked, activity, exoPlayer, prefs, transform,
                    homeFeed = home != null && !landscape && !clean) { boosting }
                .pointerInput(video.src, active, inputLocked) {
                    if (inputLocked || !active) return@pointerInput
                    detectTapGestures(
                        onPress = { try { tryAwaitRelease() } finally { boosting = false } },
                        onLongPress = { point ->
                            if (!landscape && point.x / size.width in 0.20f..0.80f) panel = PlayerPanel.MORE
                            else if (canBoost) boosting = true
                        },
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
        if (inPip) return@Box
        if (cast != null) Text("正在投屏至 ${cast.name}", color = PureWhite, modifier = Modifier.align(Alignment.Center))
        bursts.forEach { burst -> key(burst.id) { HeartBurstItem(burst) { id -> bursts.removeAll { it.id == id } } } }
        when {
            error.isNotBlank() || stalled -> Column(Modifier.align(Alignment.Center).padding(horizontal = 32.dp)
                .background(Color.Black.copy(.8f), posterShape).padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error.ifBlank { "加载时间较长，请检查网络" }, color = PureWhite, textAlign = TextAlign.Center)
                if (retryPending) Text("即将自动重试…", style = MaterialTheme.typography.bodySmall, color = PureWhite.copy(.75f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { retryPlayback() }) { Text("重新加载", color = Cyan) }
                    val next = (page + 1 until videos.size).firstOrNull { !idolQueue || videos[it].src !in vm.discovery.unavailable }
                    when {
                        next != null -> TextButton(onClick = { scope.launch { pager.animateScrollToPage(next) } }) { Text("下一个", color = PureWhite) }
                        home != null && home.feed.pager.hasNext -> TextButton(onClick = { home.feed.pager.more(true) },
                            enabled = !home.feed.pager.loadingMore) { Text("加载更多", color = PureWhite) }
                        home != null -> TextButton(onClick = home.feed::refresh) { Text("换一批", color = PureWhite) }
                        else -> TextButton(onClick = ::back) { Text("返回列表", color = PureWhite) }
                    }
                }
            }
            slow -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), strokeWidth = 3.dp)
            !playing -> Box(Modifier.align(Alignment.Center).size(64.dp).background(Color.Black.copy(.5f), CircleShape), Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, "播放", tint = PureWhite, modifier = Modifier.size(42.dp))
            }
        }
        if (inputLocked) {
            IconButton(onClick = { locked = false }, modifier = Modifier.align(Alignment.CenterStart)
                .displayCutoutPadding().padding(16.dp).background(Color.Black.copy(.58f), CircleShape)) {
                Icon(Icons.Rounded.LockOpen, "解除播放锁定", tint = PureWhite)
            }
        }
        AnimatedVisibility(visible = !clean && !boosting && !inputLocked, enter = fadeIn(tween(140)), exit = fadeOut(tween(140))) {
            PlayerControls(exoPlayer, entry, page, videos.size, vm, landscape, playing, ::back, ::rotate,
                onPanel = { panel = it }, onPlay = ::togglePlay, onLike = { vm.likes.toggle(entry) },
                onLock = { locked = true; boosting = false }, homeHeader = home?.header)
        }
        if (home != null && !clean && !landscape && page == videos.lastIndex && home.feed.pager.hasNext &&
            home.feed.pager.loadMoreError.isNotEmpty() && error.isEmpty() && !stalled && resumeHint.isEmpty()) {
            TextButton(onClick = { home.feed.pager.more(true) }, enabled = !home.feed.pager.loadingMore,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp)
                    .background(Color.Black.copy(.6f), CircleShape)) {
                Text(if (home.feed.pager.loadingMore) "加载中…" else "加载更多失败 · 重试", color = PureWhite)
            }
        }
        GestureHint(transform)
        if (!inputLocked && (boosting || (resumeHint.isNotEmpty() && rendered == entry.likeKey && error.isEmpty() && !clean))) {
            Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 66.dp)
                .background(Color.Black.copy(.75f), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (boosting) "快进中  ${prefs.holdSpeed.rateLabel()}" else resumeHint, style = MaterialTheme.typography.labelLarge, color = PureWhite)
                if (canRestart && !boosting && exoPlayer.isCurrentMediaItemSeekable) {
                    TextButton(onClick = { exoPlayer.seekTo(0); requested = true; resumeHint = "" }) {
                        Text("从头播放", color = Cyan)
                    }
                }
            }
        }
    }
    val close = { panel = null }
    when (panel) {
        PlayerPanel.QUEUE -> QueueSheet(videos, page, close) { index ->
            panel = null
            if (index != page) scope.launch { pager.scrollToPage(index) }
        }
        PlayerPanel.SPEED -> SpeedSheet(vm, close)
        PlayerPanel.OPTIONS -> PlaybackOptionsSheet(vm, landscape, mode, { playShuffled = false }, close)
        PlayerPanel.MARKS -> TimeMarkSheet(vm, entry, exoPlayer, close)
        PlayerPanel.CAST -> if (activity != null) CastSheet(activity, cast, { display = it; close() }, close, vm::showToast)
        PlayerPanel.MORE -> MoreSheet(entry, vm, mode, close,
            onMarks = { panel = PlayerPanel.MARKS },
            onPip = {
                panel = null
                display = null
                requested = true
                scope.launch {
                    withFrameNanos { }
                    if (activity?.enterVideoPip(exoPlayer) != true) vm.showToast("无法进入画中画，请检查系统权限")
                }
            },
            onCast = {
                if (activity == null || (activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                    vm.showToast("屏幕保护已启用或投屏不可用")
                } else panel = PlayerPanel.CAST
            },
            onOptions = { panel = PlayerPanel.OPTIONS },
            usingLocal = playingDownload,
            switchSource = if (entry.isLocal || entry.isNas || (!playingDownload && !vm.isDownloaded(entry.id, entry.urlCd))) null else ({
                request = PlaybackRequest(onlineOnly = playingDownload, positionMs = exoPlayer.currentPosition)
                panel = null
            }), onClear = { panel = null; clean = true },
            onCapture = { vm.captureLocalCover(entry.id, entry.src, exoPlayer.currentPosition); panel = null },
            onDelete = { panel = PlayerPanel.DELETE },
            onSkip = {
                // Home removes ignored/blocked entries from the live timeline itself.
                if (home == null) {
                    if (page < videos.lastIndex) scope.launch { pager.animateScrollToPage(page + 1) } else onBack()
                }
            })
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

@Composable
private fun BoxScope.GestureHint(transform: VideoTransform) {
    if (transform.hint.isNotEmpty()) Text(transform.hint, color = PureWhite,
        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.Center).background(Color.Black.copy(.76f), posterShape).padding(20.dp))
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun VideoEntry.toPlayerMediaItem(uri: String): ExoMediaItem = ExoMediaItem.Builder()
    .setUri(uri)
    .setMediaId(likeKey)
    .apply { if (isNas) setCustomCacheKey(id) }
    .build()
