package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*

import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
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
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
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
import com.tw.downloader.data.player.PlaybackLoad
import com.tw.downloader.data.player.StartupSource
import com.tw.downloader.data.player.PlaybackRequest
import com.tw.downloader.data.player.PlaybackOrigin
import com.tw.downloader.data.player.SeekBarState
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.data.player.playbackOrigin
import com.tw.downloader.ui.components.AppEaseOut
import com.tw.downloader.ui.components.AppIcons
import com.tw.downloader.ui.components.Haptic
import com.tw.downloader.ui.components.HeartBurst
import com.tw.downloader.ui.components.HeartBurstItem
import com.tw.downloader.ui.components.PlaybackPoster
import com.tw.downloader.ui.components.PlaybackWait
import com.tw.downloader.ui.components.SheetHost
import com.tw.downloader.ui.components.haptic
import com.tw.downloader.ui.components.mix
import com.tw.downloader.ui.components.motionEnabled
import com.tw.downloader.ui.components.posterShape
import com.tw.downloader.ui.components.posterTitle
import com.tw.downloader.ui.components.rememberPlaybackWait
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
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
    routeActive: Boolean = true,
    initialCommittedAt: Long? = null,
    openingCover: VideoEntry? = null,
    onBack: () -> Unit,
    onNeedMore: () -> Unit = {},
    onPage: (VideoEntry) -> Unit = {},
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
    val settled = pager.settledPage.coerceIn(videos.indices)
    val anchor = remember { PageAnchor() }
    val page = if (home == null) settled else anchor.locate(videos, settled)
    SideEffect { anchor.keep(videos, settled, page) }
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
    var opened by remember { mutableStateOf(false) }
    // The same clip may be queued twice. Count its turn instead of using the page number: removing an
    // earlier entry shifts the page, and must not reload the video that is playing.
    val turn = remember(videos, page) {
        videos.subList(0, page).count { it.likeKey == entry.likeKey && it.src == entry.src }
    }
    val seek = remember(entry.likeKey, entry.src, turn) {
        SeekBarState((entry.durationSec ?: 0L) * 1000L, SystemClock::elapsedRealtime)
    }
    val latestSeek by rememberUpdatedState(seek)
    val scrubbing = seek.scrubbing
    var request by remember(entry.likeKey, entry.src, turn) {
        mutableStateOf(PlaybackRequest(committedAt = if (!opened) initialCommittedAt ?: SystemClock.elapsedRealtime()
            else SystemClock.elapsedRealtime()))
    }
    SideEffect { opened = true }
    val scrolling = pager.isScrollInProgress
    var forcedLandscape by remember { mutableStateOf(false) }
    var clean by remember { mutableStateOf(false) }
    var locked by remember(landscape) { mutableStateOf(false) }
    val inputLocked = locked && landscape && !inPip
    var panel by remember { mutableStateOf<PlayerPanel?>(null) }
    var boosting by remember { mutableStateOf(false) }
    var requested by remember(entry.likeKey, entry.src) { mutableStateOf(restored?.playing ?: true) }
    val latestRequested by rememberUpdatedState(requested)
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
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = if (mode == PlayMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = if (vm.playerPrefs.muted) 0f else 1f
                setPlaybackSpeed(vm.playerPrefs.playbackRate)
            }
    }

    val attempt = request
    val load = remember(exoPlayer, attempt) { PlaybackLoad(attempt.committedAt ?: SystemClock.elapsedRealtime()) }
    val latestLoad by rememberUpdatedState(load)
    val latestRouteActive by rememberUpdatedState(routeActive)
    val latestVideos by rememberUpdatedState(videos)
    val latestPage by rememberUpdatedState(page)
    var playingDownload by remember(load) { mutableStateOf(false) }
    var origin by remember(load) { mutableStateOf<PlaybackOrigin?>(null) }
    var cached by remember(load) { mutableStateOf(false) }
    var prepared by remember(load) { mutableStateOf(false) }
    var ended by remember(load) { mutableStateOf(false) }
    var expiredUrl by remember(load) { mutableStateOf<String?>(null) }
    var transientError by remember(load) { mutableStateOf(false) }
    val error = load.error
    val buffering = load.buffering
    val cast = display
    if (activity != null && cast != null) CastSurface(activity, cast, exoPlayer) {
        display = null; vm.showToast("投屏已断开")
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
    val homePaused = !routeActive || home?.paused == true
    val resumeOnStart by rememberUpdatedState { prepared && requested && panel == null && !homePaused && error.isEmpty() && !scrubbing }
    DisposableEffect(lifecycle, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    display = null
                    visible = false
                    vm.stopPrefetch()
                    // A stopped activity may not recompose until the next frame after foregrounding.
                    exoPlayer.pause()
                    exoPlayer.holdFocus(false)
                }
                Lifecycle.Event.ON_START -> {
                    visible = true
                    val resume = resumeOnStart()
                    if (resume) exoPlayer.holdFocus(!vm.playerPrefs.muted)
                    exoPlayer.playWhenReady = resume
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
    fun currentAttempt() = latestRouteActive && latestLoad === load && request === attempt &&
        pager.settledPage.coerceIn(latestVideos.indices) == latestPage
    fun currentMedia() = currentAttempt() && exoPlayer.currentMediaItem?.mediaId == load.mediaId
    DisposableEffect(load) {
        val analytics = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (!currentMedia() || !load.matches(eventTime) || !load.rendered(renderTimeMs)) return
                clock.playing(exoPlayer.isPlaying)
                val key = currentVideo.likeKey
                if (!privateMode && key in vm.library.state.unavailable) vm.library.update { it.availability(key, false) }
            }

            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, failure: PlaybackException) {
                if (currentMedia() && load.matches(eventTime)) handleFailure(failure)
            }

            private fun handleFailure(failure: PlaybackException) {
                if (playingDownload) {
                    request = PlaybackRequest(onlineOnly = true, positionMs = seek.restingMs(exoPlayer.currentPosition), committedAt = SystemClock.elapsedRealtime())
                    vm.showToast(vm.sourceFailed(exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString().orEmpty()))
                    return
                }
                val video = currentVideo
                val key = video.likeKey
                val status = generateSequence<Throwable>(failure) { it.cause }
                    .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode
                val missing = failure.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND || status == 404 || status == 410
                transientError = !video.isLocal && (failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    failure.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || status in listOf(502, 503, 504))
                if (idolQueue && missing) {
                    vm.discovery.itemMissing(video.src)
                    expiredUrl = video.src
                }
                if (!privateMode && missing) {
                    vm.library.update { it.availability(key, true) }
                }
                load.error = when {
                    status == 401 || status == 403 -> if (video.isNas) "无权访问，请检查 NAS 账号和目录权限" else "播放链接已失效或无权访问"
                    missing && video.isLocal -> "文件已移动或删除，请重新扫描本地目录"
                    missing && video.isNas -> "找不到 NAS 文件，请检查源目录"
                    missing -> "视频已下架或链接失效"
                    status == 429 -> "访问过于频繁，请稍后再试"
                    transientError -> if (video.isNas) "无法连接 NAS，请检查网络或服务器" else "网络连接失败，请检查网络或代理"
                    failure.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "设备不支持此视频格式"
                    failure.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "读取权限不足，请重新授权文件夹"
                    else -> "无法播放此视频（${failure.errorCode}）"
                }
            }
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (!currentMedia()) return
                load.buffering = state == Player.STATE_BUFFERING
                if (idolQueue && state == Player.STATE_READY) vm.discovery.itemReady(currentVideo.src, exoPlayer.duration)
                ended = state == Player.STATE_ENDED
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (currentMedia() && !playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) cancelPlay()
            }
        }
        exoPlayer.addAnalyticsListener(analytics)
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeAnalyticsListener(analytics)
            exoPlayer.removeListener(listener)
        }
    }
    DisposableEffect(exoPlayer) {
        onDispose {
            // Persist this channel's exact position even for short clips not yet in watch history.
            if (timeline != null && timeline.generation == generation &&
                exoPlayer.currentMediaItem?.localConfiguration?.tag == currentVideo.likeKey) {
                val position = if (exoPlayer.playbackState == Player.STATE_ENDED) 0L
                    else latestSeek.restingMs(exoPlayer.currentPosition).coerceAtLeast(0L)
                timeline.playback = HomeTimeline.Playback(currentVideo.id, position, latestRequested)
            }
            exoPlayer.release()
        }
    }
    // Count only actual playback, never the saved offset, a drag or time spent buffering.
    fun checkpoint(completed: Boolean = false) {
        if (privateMode || clock.elapsedMs < 2_000 || exoPlayer.currentMediaItem?.localConfiguration?.tag != entry.likeKey) return
        if (entry.isLocal && vm.localItems.none { it.uri == entry.src }) return
        val duration = exoPlayer.duration.takeIf { it > 0 } ?: ((entry.durationSec ?: 0) * 1000)
        // During page disposal the old item may still be in the player, but no longer in composition.
        val bar = if (exoPlayer.currentMediaItem?.mediaId == latestLoad.mediaId) latestSeek else seek
        val position = if (completed && duration > 0L) duration else bar.restingMs(exoPlayer.currentPosition)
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
                val active = isPlaying && latestLoad.firstFrame && exoPlayer.currentMediaItem?.localConfiguration?.tag == entry.likeKey
                clock.playing(active)
                if (!active) checkpoint()
            }
            override fun onMediaItemTransition(mediaItem: ExoMediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && mediaItem?.localConfiguration?.tag == entry.likeKey) {
                    completed(); checkpoint(completed = true)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && exoPlayer.currentMediaItem?.localConfiguration?.tag == entry.likeKey) completed()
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
    LaunchedEffect(load, routeActive) {
        if (!routeActive || prepared || load.error.isNotEmpty()) return@LaunchedEffect
        exoPlayer.pause()
        exoPlayer.clearMediaItems()
        boosting = false
        resumeHint = ""
        canRestart = false
        // An active channel or a source switch is not a new viewing session.
        val resume = request.positionMs ?: restored?.positionMs
            ?: vm.playbackHistory.find(entry)?.resumePosition(prefs.resumePolicy) ?: 0L
        if (request.positionMs == null) {
            // Let another fling cancel this page before doing a disk lookup or creating a decoder.
            if (page != initialIndex) delay(40)
            snapshotFlow { pager.isScrollInProgress }.first { !it }
        }
        val uri = try {
            val offline = if (entry.isNas && !request.onlineOnly) offlineUri(entry) else null
            if (entry.isNas && playbackFactory == null && offline == null) {
                load.error = "原 NAS 连接不可用，请检查连接或密码"
                return@LaunchedEffect
            }
            if (hosted && hostedFactory == null) {
                load.error = "NAS 下载连接已变更，请从下载中心重新打开"
                return@LaunchedEffect
            }
            if (hosted) entry.src else offline ?: request.resolve(entry) { _, _ -> vm.playbackSource(entry) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            load.error = "读取播放来源失败，请检查文件或访问权限"
            return@LaunchedEffect
        }
        currentCoroutineContext().ensureActive()
        if (!currentAttempt()) return@LaunchedEffect
        load.resolvedAt = SystemClock.elapsedRealtime()
        playingDownload = uri != entry.src
        origin = playbackOrigin(uri, nasEntry = entry.isNas)
        try {
            load.source = if (privateMode) null else when {
                uri.startsWith("content:") || uri.startsWith("file:") || uri.startsWith('/') || entry.isLocal -> StartupSource.LOCAL
                entry.isNas || hosted -> StartupSource.NAS
                else -> StartupSource.ONLINE_COLD
            }
            // Signed NAS addresses change every few hours, so caching them would only fill the disk.
            val upstream = playbackFactory ?: VideoCacheManager.playbackFactory(context, playbackClient,
                privateMode || (playingDownload && uri.startsWith("http")),
                onCacheRead = if (load.source == StartupSource.ONLINE_COLD) load::readCache else null)
            cached = upstream is CacheDataSource.Factory
            val source = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, upstream))
                .createMediaSource(entry.toPlayerMediaItem(uri, load.mediaId))
            exoPlayer.setMediaSource(source, resume)
            load.preparedAt = SystemClock.elapsedRealtime()
            exoPlayer.prepare()
        } catch (_: RuntimeException) {
            load.error = "无法打开播放来源，请重试或切换视频"
            return@LaunchedEffect
        }
        prepared = true
        canRestart = resume > 0 && request.positionMs == null
        resumeHint = listOfNotNull(
            if (hosted) "NAS 播放" else if (uri != entry.src) vm.sourceLabel(uri).ifEmpty { null } else if (privateMode) "无痕播放" else null,
            if (canRestart) "已续播至 " + FormatUtils.fmtDurationMs(resume) else null,
        ).joinToString(" · ")
    }
    val shouldPlay = prepared && visible && requested && panel == null && !homePaused && error.isEmpty() && !scrubbing
    HoldAudioFocus(exoPlayer, prefs.muted, visible && routeActive, shouldPlay && !ended)
    LaunchedEffect(load, visible, requested, panel, prepared, homePaused, error, scrubbing) {
        exoPlayer.playWhenReady = shouldPlay
    }
    BindSeekBar(seek, exoPlayer, load, active = visible && routeActive, origin = origin, cached = cached, privateMode = privateMode)
    val land by rememberUpdatedState { position: Long -> exoPlayer.landAt(position) }
    LaunchedEffect(entry.likeKey) { onPage(entry) }
    LaunchedEffect(exoPlayer, prefs, mode, boosting) {
        exoPlayer.volume = if (prefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (mode == PlayMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(if (boosting) prefs.holdSpeed else prefs.playbackRate)
    }
    LaunchedEffect(page, videos.size) {
        if (routeActive && !entry.isLocal && !entry.isNas && page >= videos.size - 4) onNeedMore()
    }
    val nextPage = remember(page, videos.size, mode) { mode.next(page, videos.size) }
    LaunchedEffect(expiredUrl, visible, panel, page) {
        if (expiredUrl != entry.src || !visible || panel != null) return@LaunchedEffect
        snapshotFlow { pager.isScrollInProgress }.first { !it }
        val next = (page + 1 until videos.size).firstOrNull { videos[it].src !in vm.discovery.unavailable }
        if (next != null && pager.settledPage == page) pager.scrollToPage(next)
    }
    LaunchedEffect(load, videos.size, visible, panel, load.firstFrame, scrolling, buffering, error, nextPage, homePaused) {
        vm.stopPrefetch()
        if (!visible || panel != null || homePaused || scrolling || buffering || !load.firstFrame || error.isNotEmpty() ||
            privateMode || hosted || entry.isLocal || (entry.isNas && playingDownload)) return@LaunchedEffect
        delay(450)
        val indices = listOfNotNull(nextPage) + (page + 1..page + 4)
        val neighbors = indices.distinct().filter { it != page }.mapNotNull { videos.getOrNull(it) }
        vm.prefetchVideos(neighbors.filter { it.nasSourceKey == entry.nasSourceKey }, playbackFactory)
    }
    LaunchedEffect(ended, visible, panel, nextPage, page, requested, homePaused, scrubbing) {
        if (!ended || !visible || panel != null || homePaused || !requested || scrubbing) return@LaunchedEffect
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
    DisposableEffect(view, visible, requested, panel, ended, error, homePaused) {
        val previous = view.keepScreenOn
        view.keepScreenOn = visible && requested && panel == null && !ended && error.isBlank() && !homePaused
        onDispose { view.keepScreenOn = previous }
    }
    fun retryPlayback() {
        val position = if (prepared && exoPlayer.currentMediaItem?.mediaId == load.mediaId)
            seek.restingMs(exoPlayer.currentPosition).coerceAtLeast(0L) else request.positionMs
        requested = true
        request = PlaybackRequest(onlineOnly = request.onlineOnly, positionMs = position, committedAt = SystemClock.elapsedRealtime())
    }
    val retryPending = transientError && !retried && error.isNotEmpty() && visible && requested && !homePaused && panel == null && !scrolling
    val wait = rememberPlaybackWait(load, visible && requested && !homePaused && panel == null && !scrubbing)
    val stalled = wait == PlaybackWait.STARTUP_SLOW || wait == PlaybackWait.BUFFERING_SLOW
    LaunchedEffect(error, stalled) {
        if (error.isNotEmpty() || stalled) locked = false
    }
    LaunchedEffect(entry.src, request, retryPending) {
        if (!retryPending) return@LaunchedEffect
        delay(1_800)
        retried = true
        retryPlayback()
    }
    LaunchedEffect(load, load.firstFrame, resumeHint) {
        if (load.firstFrame && resumeHint.isNotEmpty()) { delay(if (canRestart) 4_000L else 1_800L); resumeHint = "" }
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
    val playing = requested && !ended && error.isEmpty()
    val canBoost by rememberUpdatedState(playing && panel == null)
    val streak = remember(entry.likeKey, entry.src, turn) { TapStreak(SystemClock::elapsedRealtime) }
    fun likeAt(point: Offset) {
        vm.likes.setLiked(currentVideo, true)
        view.haptic(Haptic.CONFIRM)
        if (bursts.size < 12) bursts.add(HeartBurst(System.nanoTime(), point.x, point.y, Random.nextFloat() * 50f - 25f, Heart))
    }
    val loading = error.isEmpty() && wait != PlaybackWait.NONE
    // Everything except the bar steps aside while the time matters most.
    val bare = clean || inputLocked
    val overlay = animateFloatAsState(if (boosting || scrubbing) 0f else 1f, tween(160), label = "浮层")
    val entrance = home?.entrance
    Box(Modifier.fillMaxSize().background(PlayerBg)) {
        // Keep one TextureView alive while changing pages, even while the next poster is covering it.
        Box(Modifier.fillMaxSize().graphicsLayer {
            translationY = (page - pager.currentPage - pager.currentPageOffsetFraction) * size.height
            alpha = entrance?.invoke() ?: 1f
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
                (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView).apply {
                    setKeepContentOnPlayerReset(true)
                }
            }, update = {
                val target = if (cast == null) exoPlayer else null
                if (it.player !== target) it.player = target
                it.resizeMode = when (fit) {
                    VideoFit.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    VideoFit.CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            }, onRelease = { it.player = null })
        }
        VerticalPager(state = pager, userScrollEnabled = !inputLocked && !scrubbing, beyondViewportPageCount = 1,
            key = if (home == null) null else { index -> videos[index].id },
            flingBehavior = pageFling(pager),
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = entrance?.invoke() ?: 1f }) { index ->
            val video = videos.getOrNull(index) ?: return@VerticalPager
            val active = page == index
            val ready = active && load.firstFrame
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()
                    .playerGestures(active && !inputLocked, activity, seek, prefs, transform,
                        // A single clip has no page to turn, so its edges keep brightness and volume.
                        pageOnly = !landscape && (home != null || videos.size > 1), boosting = { boosting }, onSeek = { land(it) })
                    .pointerInput(video.src, active, inputLocked, landscape, streak) {
                        if (inputLocked || !active) return@pointerInput
                        detectTapGestures(
                            onPress = { point ->
                                val again = streak.press()
                                try {
                                    if (tryAwaitRelease() && again) likeAt(point)
                                } finally { boosting = false }
                            },
                            onLongPress = { point ->
                                if (!landscape && point.x / size.width in 0.20f..0.80f) {
                                    view.haptic(Haptic.LONG)
                                    panel = PlayerPanel.MORE
                                } else if (canBoost) {
                                    view.haptic(Haptic.LONG)
                                    boosting = true
                                }
                            },
                            onTap = { if (streak.tap()) tap() },
                            onDoubleTap = { point: Offset -> if (streak.doubleTap()) likeAt(point) },
                        )
                    }, contentAlignment = Alignment.Center) {
                    val coverScale = when (fit) {
                        VideoFit.FIT -> ContentScale.Fit
                        VideoFit.CROP -> ContentScale.Crop
                        else -> ContentScale.FillBounds
                    }
                    val coverFrame = when (fit) {
                        VideoFit.WIDE -> Modifier.aspectRatio(16f / 9f)
                        VideoFit.CLASSIC -> Modifier.aspectRatio(4f / 3f)
                        else -> Modifier.fillMaxSize()
                    }
                    PlaybackPoster(video.poster, video.posterTitle(), coverFrame,
                        visible = !ready, contentScale = coverScale)
                }
                if (!landscape && !inPip) AnimatedVisibility(!bare, enter = fadeIn(tween(140)), exit = fadeOut(tween(140))) {
                    Box(Modifier.fillMaxSize()) {
                        ShortVideoControls(video, vm, playing = ready && playing, opacity = { if (active) overlay.value else 1f },
                            panel = { if (active) panel = it }, onLike = { vm.likes.toggle(video) })
                        PortraitProgress(if (active) seek else null, paused = !playing, loading = loading,
                            onSeek = { land(it) }, onRefused = { vm.showToast(seek.refusal()) })
                    }
                }
            }
        }
        if (openingCover != null && !inPip) {
            PlaybackPoster(openingCover.poster, openingCover.posterTitle(), Modifier.matchParentSize(),
                visible = false, discoveryKey = openingCover.likeKey)
        }
        if (inPip) return@Box
        if (cast != null) Text("正在投屏至 ${cast.name}", color = PureWhite, modifier = Modifier.align(Alignment.Center))
        bursts.forEach { burst -> key(burst.id) { HeartBurstItem(burst) { id -> bursts.removeAll { it.id == id } } } }
        when {
            error.isNotBlank() || stalled -> Column(Modifier.align(Alignment.Center).padding(horizontal = 32.dp)
                .background(Color.Black.copy(.8f), posterShape).padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(error.ifBlank { if (wait == PlaybackWait.BUFFERING_SLOW) "播放缓冲时间较长，请检查网络" else "等待首帧时间较长，请检查网络" }, color = PureWhite, textAlign = TextAlign.Center)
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
            // In portrait the progress line pulses instead, and the picture stays clear.
            loading && (landscape || bare) -> {
                val indicator = if (wait == PlaybackWait.BUFFERING) 24.dp else 36.dp
                CircularProgressIndicator(Modifier.align(Alignment.Center).size(indicator), color = Cyan, strokeWidth = 3.dp)
            }
        }
        PausedGlyph(!playing && !loading && !stalled && !scrubbing && error.isBlank())
        if (inputLocked) {
            IconButton(onClick = { locked = false }, modifier = Modifier.align(Alignment.CenterStart)
                .displayCutoutPadding().padding(16.dp).background(Color.Black.copy(.58f), CircleShape)) {
                Icon(Icons.Rounded.LockOpen, "解除播放锁定", tint = PureWhite)
            }
        }
        AnimatedVisibility(visible = !bare, enter = fadeIn(tween(140)), exit = fadeOut(tween(140))) {
            PlayerControls(seek, entry, page, videos.size, vm, landscape, playing, loading, { overlay.value }, ::back, ::rotate,
                onPanel = { panel = it }, onPlay = ::togglePlay, onLike = { vm.likes.toggle(entry) },
                onLock = { locked = true; boosting = false }, onSeek = { land(it) },
                onRefused = { vm.showToast(seek.refusal()) }, homeHeader = home?.header)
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
        BoostHint(boosting && !inputLocked, prefs.holdSpeed.rateLabel(),
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 66.dp))
        // Keep the last text while the pill fades, an empty one would collapse in front of the viewer.
        var hintText by remember { mutableStateOf("") }
        SideEffect { if (resumeHint.isNotEmpty()) hintText = resumeHint }
        AnimatedVisibility(resumeHint.isNotEmpty() && load.firstFrame && error.isEmpty() && !bare && !boosting && !scrubbing,
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 66.dp),
            enter = fadeIn(tween(160)) + slideInVertically(tween(220, easing = AppEaseOut)) { -it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { -it / 2 }) {
            Row(Modifier.background(Color.Black.copy(.75f), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(resumeHint.ifEmpty { hintText }, style = MaterialTheme.typography.labelLarge, color = PureWhite)
                if (canRestart && !seek.blocked) {
                    TextButton(onClick = { exoPlayer.landAt(0L); requested = true; resumeHint = "" }) {
                        Text("从头播放", color = Cyan)
                    }
                }
            }
        }
    }
    val close = { panel = null }
    fun enterPip() {
        panel = null
        display = null
        requested = true
        scope.launch {
            // The sheet is a window of its own, it would be captured in the small picture while it slides away.
            delay(if (motionEnabled()) 320L else 32L)
            if (activity?.enterVideoPip(exoPlayer) != true) vm.showToast("无法进入画中画，请检查系统权限")
        }
    }
    fun openCast() {
        if (activity == null || (activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0) {
            vm.showToast("屏幕保护已启用或投屏不可用")
        } else panel = PlayerPanel.CAST
    }
    // "Not interested" turns the page while its sheet is still sliding away. Keep showing the video it was opened for.
    var sheetEntry by remember { mutableStateOf(entry) }
    SideEffect { if (panel != null) sheetEntry = entry }
    val subject = if (panel != null) entry else sheetEntry
    SheetHost(panel.takeIf { it != PlayerPanel.DELETE }) { shown ->
        when (shown) {
            PlayerPanel.QUEUE -> QueueSheet(videos, page, close) { index ->
                panel = null
                if (index != page) scope.launch { pager.scrollToPage(index) }
            }
            PlayerPanel.SPEED -> SpeedSheet(vm, close)
            PlayerPanel.OPTIONS -> PlaybackOptionsSheet(vm, landscape, mode, { playShuffled = false }, close,
                onPip = ::enterPip, onCast = ::openCast, onClear = { panel = null; clean = true })
            PlayerPanel.MARKS -> TimeMarkSheet(vm, subject, exoPlayer, close)
            PlayerPanel.CAST -> if (activity != null) CastSheet(activity, cast, { display = it; close() }, close, vm::showToast)
            PlayerPanel.MORE -> MoreSheet(subject, vm, mode, landscape, close,
                onMarks = { panel = PlayerPanel.MARKS },
                onOptions = { panel = PlayerPanel.OPTIONS },
                onRotate = ::rotate,
                usingLocal = playingDownload,
                sourceDetail = when (origin) {
                    PlaybackOrigin.PHONE -> "手机本地"
                    PlaybackOrigin.NAS_COPY -> "NAS 副本"
                    PlaybackOrigin.NAS_RELAY -> "NAS 中转"
                    PlaybackOrigin.NAS_FILE -> "NAS 文件"
                    else -> "在线原站"
                } + " · " + when {
                    playingDownload -> "切换在线"
                    vm.isDownloaded(subject.id, subject.urlCd) -> "切换本地"
                    vm.nasMedia.has(subject.id) -> "切换 NAS"
                    else -> "切换在线"
                },
                switchSource = if (subject.isLocal || subject.isNas || (!playingDownload && !vm.isDownloaded(subject.id, subject.urlCd) && !vm.nasMedia.has(subject.id))) null else ({
                    request = PlaybackRequest(onlineOnly = playingDownload, positionMs = seek.restingMs(exoPlayer.currentPosition),
                        committedAt = SystemClock.elapsedRealtime())
                    panel = null
                }),
                onCapture = { vm.captureLocalCover(subject.id, subject.src, exoPlayer.currentPosition); panel = null },
                onDelete = { panel = PlayerPanel.DELETE },
                onSkip = {
                    // Home removes ignored/blocked entries from the live timeline itself.
                    if (home == null) {
                        if (page < videos.lastIndex) scope.launch { pager.animateScrollToPage(page + 1) } else onBack()
                    }
                })
            PlayerPanel.DELETE -> Unit
        }
    }
    if (panel == PlayerPanel.DELETE) AlertDialog(onDismissRequest = close, title = { Text("删除本地视频？") },
        text = { Text("将从设备删除「${entry.title.take(48)}」，此操作无法撤销。") },
        confirmButton = { TextButton(onClick = {
            vm.localItems.find { it.uri == entry.src }?.let { vm.deleteLocalItems(listOf(it)) }
            panel = null
        }) { Text("删除", color = Error) } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

/** Three chevrons run past while the finger holds the faster speed. */
@Composable
internal fun BoostHint(visible: Boolean, speed: String, modifier: Modifier) {
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(120)) + scaleIn(tween(180, easing = AppEaseOut), initialScale = .8f),
        exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = .9f)) {
        val run = if (motionEnabled()) rememberInfiniteTransition(label = "倍速").animateFloat(
            0f, 3f, infiniteRepeatable(tween(720, easing = LinearEasing)), label = "倍速箭头") else null
        Row(Modifier.background(Color.Black.copy(.6f), CircleShape).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("$speed 快进中", style = MaterialTheme.typography.labelLarge, color = PureWhite)
            Spacer(Modifier.width(6.dp))
            repeat(3) { index ->
                Icon(AppIcons.Play, null, tint = PureWhite, modifier = Modifier.padding(start = 2.dp).size(9.dp).graphicsLayer {
                    val distance = ((run?.value ?: 1f) - index + 3f) % 3f
                    alpha = if (run == null) .9f else mix(1f, .25f, distance / 2f)
                })
            }
        }
    }
}

/**
 * A keyed pager finds its video again only while measuring. In the composition before that, its old page
 * number may already point to the next video, which would start loading for one frame.
 */
internal class PageAnchor {
    private var videos = emptyList<VideoEntry>()
    private var settled = -1
    private var page = -1

    fun locate(next: List<VideoEntry>, now: Int): Int {
        if (now != settled) return now
        val id = videos.getOrNull(page)?.id ?: return now
        if (next.getOrNull(page)?.id == id) return page
        return next.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: now
    }

    fun keep(videos: List<VideoEntry>, settled: Int, page: Int) {
        this.videos = videos
        this.settled = settled
        this.page = page
    }
}

@Composable
private fun BoxScope.GestureHint(transform: VideoTransform) {
    if (transform.hint.isNotEmpty()) Text(transform.hint, color = PureWhite,
        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.Center).background(Color.Black.copy(.76f), posterShape).padding(20.dp))
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun VideoEntry.toPlayerMediaItem(uri: String, mediaId: String): ExoMediaItem = ExoMediaItem.Builder()
    .setUri(uri)
    .setMediaId(mediaId)
    .setTag(likeKey)
    .apply { if (isNas) setCustomCacheKey(id) }
    .build()
