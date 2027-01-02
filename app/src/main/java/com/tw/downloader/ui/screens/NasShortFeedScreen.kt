package com.tw.downloader.ui.screens

import android.os.SystemClock
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.ErrorOutline

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.tw.downloader.R
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasEntry
import com.tw.downloader.data.nas.NasPlayback
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.NasUrls
import com.tw.downloader.data.nas.OpenListAuth
import com.tw.downloader.data.nas.sourceKey
import com.tw.downloader.data.model.PlayerPrefs
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.PlaybackLoad
import com.tw.downloader.data.player.PlaybackOrigin
import com.tw.downloader.data.player.SeekBarState
import com.tw.downloader.data.player.StartupSource
import com.tw.downloader.data.player.playbackOrigin
import com.tw.downloader.ui.components.AppIcons
import com.tw.downloader.ui.components.Haptic
import com.tw.downloader.ui.components.HeartBurst
import com.tw.downloader.ui.components.HeartBurstItem
import com.tw.downloader.ui.components.PlaybackPoster
import com.tw.downloader.ui.components.PlaybackWait
import com.tw.downloader.ui.components.ToolButton
import com.tw.downloader.ui.components.haptic
import com.tw.downloader.ui.components.mix
import com.tw.downloader.ui.components.pageGutter
import com.tw.downloader.ui.components.posterShape
import com.tw.downloader.ui.components.rememberPlaybackWait
import com.tw.downloader.ui.components.seekBarTouch
import com.tw.downloader.ui.components.skeleton
import com.tw.downloader.ui.theme.Cyan
import com.tw.downloader.ui.theme.Heart
import com.tw.downloader.ui.theme.PlayerBg
import com.tw.downloader.ui.theme.PureWhite
import com.tw.downloader.ui.theme.SurfaceVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.random.Random
import com.tw.downloader.viewmodel.VideoLikes

internal sealed interface NasFeedItem {
    val title: String

    data class Video(val entry: NasEntry, override val title: String = entry.name) : NasFeedItem
    data class ImageAlbum(
        override val title: String,
        val images: List<NasEntry>,
    ) : NasFeedItem
}

private suspend fun resolveNasMediaUrl(
    conn: NasConnection,
    entry: NasEntry,
    offlineUri: suspend (NasEntry) -> String?,
): String {
    offlineUri(entry)?.let { return it }
    return when (conn.protocol) {
        NasProtocol.WEBDAV -> NasUrls.webdavFileUrl(conn, entry.path)
        NasProtocol.OPENLIST -> withContext(Dispatchers.IO) {
            OpenListAuth.resolveDownloadUrlBlocking(conn, entry)
        }
        NasProtocol.SMB -> NasUrls.smbUri(conn, entry.path)
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun NasShortFeedScreen(
    connection: NasConnection,
    items: List<NasFeedItem>,
    initialIndex: Int = 0,
    privateMode: Boolean = false,
    routeActive: Boolean = true,
    initialCommittedAt: Long? = null,
    poster: (NasEntry) -> String = { "" },
    offlineUri: suspend (NasEntry) -> String? = { null },
    likes: VideoLikes? = null,
    videoEntry: (NasEntry) -> VideoEntry? = { null },
    prefs: PlayerPrefs = PlayerPrefs(),
    onToggleMuted: () -> Unit = {},
    onMessage: (String) -> Unit = {},
    onClose: () -> Unit,
) {
    BackHandler(enabled = routeActive, onBack = onClose)
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize().background(PlayerBg)) {
            VideoHeader { ToolButton(AppIcons.Back, "返回", PureWhite, action = onClose) }
            Text("暂无可浏览的视频或图片合集", color = PureWhite, modifier = Modifier.align(Alignment.Center))
        }
        return
    }

    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val safeStart = initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeStart, pageCount = { items.size })
    val settledPage = pagerState.settledPage.coerceIn(0, items.lastIndex)
    val activeItem = items[settledPage]
    val bursts = remember { mutableStateListOf<HeartBurst>() }

    // Single shared ExoPlayer so only one hardware decoder is ever active.
    val connKey = remember(connection) { "${connection.sourceKey()}\u0000${connection.password.hashCode()}\u0000${connection.password.length}" }
    val exoPlayer = remember(connKey, privateMode) {
        val upstream = NasPlayback.createDataSourceFactory(context, connection, privateMode)
        val dsFactory = DefaultDataSource.Factory(context, upstream)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dsFactory))
            // HoldAudioFocus enables focus handling before audible playback starts.
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
            }
    }

    // Origin-scoped ImageLoader for album photos so OpenList login tokens work and never leak across redirects.
    // Derived from the app's loader: a second disk cache on the same folder would corrupt both. Its own memory
    // cache is dropped with the page, and private browsing leaves nothing on disk.
    val imageLoader = remember(connKey, privateMode) {
        context.imageLoader.newBuilder()
            .okHttpClient(OpenListAuth.originScopedClient(connection, readTimeoutSec = 30, followRedirects = true))
            .memoryCache { MemoryCache.Builder(context).maxSizePercent(.15).build() }
            .diskCachePolicy(if (privateMode) CachePolicy.DISABLED else CachePolicy.ENABLED)
            .build()
    }
    DisposableEffect(imageLoader) {
        onDispose { imageLoader.shutdown() }
    }

    var visible by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var paused by remember(settledPage) { mutableStateOf(false) }
    val video = (activeItem as? NasFeedItem.Video)?.entry
    var retryToken by remember(settledPage, video) { mutableIntStateOf(0) }
    var skipOffline by remember(settledPage, video) { mutableStateOf(false) }
    val attempt = retryToken
    var opened by remember { mutableStateOf(false) }
    val load = remember(exoPlayer, settledPage, video, attempt) {
        video?.let { PlaybackLoad(if (!opened) initialCommittedAt ?: SystemClock.elapsedRealtime() else SystemClock.elapsedRealtime()) }
    }
    var usedOffline by remember(load) { mutableStateOf(false) }
    SideEffect { opened = true }
    val latestLoad by rememberUpdatedState(load)
    var origin by remember(load) { mutableStateOf<PlaybackOrigin?>(null) }
    val latestRouteActive by rememberUpdatedState(routeActive)
    val errorMsg = load?.error.orEmpty()
    val seek = remember(settledPage, video) {
        SeekBarState((video?.let(videoEntry)?.durationSec ?: 0L) * 1000L, SystemClock::elapsedRealtime)
    }
    val scrubbing = seek.scrubbing
    val transform = remember(settledPage, video) { VideoTransform() }
    var boosting by remember(settledPage) { mutableStateOf(false) }
    val streak = remember(settledPage, video) { TapStreak(SystemClock::elapsedRealtime) }
    val view = LocalView.current
    val wait = rememberPlaybackWait(load, visible && !paused && routeActive && !scrubbing)
    fun current() = latestRouteActive && latestLoad === load && pagerState.settledPage == settledPage && retryToken == attempt

    DisposableEffect(exoPlayer) { onDispose { exoPlayer.release() } }
    DisposableEffect(exoPlayer, load) {
        if (load == null) return@DisposableEffect onDispose { }
        val analytics = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (current() && load.matches(eventTime)) load.rendered(renderTimeMs)
            }

            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                if (!current() || !load.matches(eventTime)) return
                load.error = if (usedOffline) {
                    "离线副本无法播放，点重试改用在线播放"
                } else when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接失败，请检查地址与网络"
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "无权访问或链接失效（${error.errorCode}）"
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "设备不支持此视频格式"
                    else -> "无法播放此视频（${error.errorCode}）"
                }
            }
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (current() && exoPlayer.currentMediaItem?.mediaId == load.mediaId) {
                    load.buffering = state == Player.STATE_BUFFERING
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // The system paused playback while visible. Show it, so that one tap resumes instead of pausing once more.
                if (current() && visible && !playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) paused = true
            }
        }
        exoPlayer.addAnalyticsListener(analytics)
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeAnalyticsListener(analytics)
            exoPlayer.removeListener(listener)
        }
    }

    val prepared = load?.preparedAt != null
    val resumeOnStart by rememberUpdatedState {
        prepared && routeActive && !paused && errorMsg.isEmpty() && !scrubbing
    }
    DisposableEffect(lifecycle, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    visible = false
                    exoPlayer.pause()
                    exoPlayer.holdFocus(false)
                }
                Lifecycle.Event.ON_START -> {
                    visible = true
                    val resume = resumeOnStart()
                    if (resume) exoPlayer.holdFocus(!prefs.muted)
                    exoPlayer.playWhenReady = resume
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(exoPlayer, load, routeActive) {
        if (!routeActive || load?.preparedAt != null) return@LaunchedEffect
        exoPlayer.pause()
        exoPlayer.clearMediaItems()
        if (video == null || load == null) return@LaunchedEffect
        try {
            val offline = if (skipOffline) null else offlineUri(video)
            val url = offline ?: resolveNasMediaUrl(connection, video, { null })
            ensureActive()
            if (!current()) return@LaunchedEffect
            usedOffline = offline != null
            load.resolvedAt = SystemClock.elapsedRealtime()
            origin = playbackOrigin(url, nasEntry = true)
            if (!privateMode) load.source = if (url.startsWith("content:") || url.startsWith("file:") || url.startsWith('/'))
                StartupSource.LOCAL else StartupSource.NAS
            exoPlayer.setMediaItem(MediaItem.Builder().setUri(url).setMediaId(load.mediaId).build())
            load.preparedAt = SystemClock.elapsedRealtime()
            exoPlayer.prepare()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (current()) load.error = "无法打开视频，请检查 NAS 网络与访问权限"
        }
    }

    val running = prepared && routeActive && visible && !paused && errorMsg.isEmpty()
    HoldAudioFocus(exoPlayer, prefs.muted, visible && routeActive && video != null, running && !scrubbing)
    LaunchedEffect(exoPlayer, load, running, scrubbing) { exoPlayer.playWhenReady = running && !scrubbing }
    LaunchedEffect(exoPlayer, prefs, boosting) {
        exoPlayer.volume = if (prefs.muted) 0f else 1f
        exoPlayer.setPlaybackSpeed(if (boosting) prefs.holdSpeed else prefs.playbackRate)
    }
    // Browsing an album also takes longer than most screen timeouts.
    val awake = running || (video == null && visible && routeActive)
    DisposableEffect(view, awake) {
        val previous = view.keepScreenOn
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = previous }
    }
    BindSeekBar(seek, exoPlayer, load, active = visible && routeActive, origin = origin, cached = !privateMode, privateMode = privateMode)
    val land by rememberUpdatedState { position: Long -> exoPlayer.landAt(position) }

    Box(Modifier.fillMaxSize().background(PlayerBg)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = !scrubbing,
            flingBehavior = pageFling(pagerState),
        ) { page ->
            val isSettled = page == settledPage
            when (val item = items[page]) {
                is NasFeedItem.Video -> {
                    val likeTarget = videoEntry(item.entry)
                    NasShortVideoPage(
                        entry = item.entry,
                        exoPlayer = if (isSettled) exoPlayer else null,
                        seek = if (isSettled) seek else null,
                        transform = transform,
                        streak = streak,
                        prefs = prefs,
                        boosting = boosting && isSettled,
                        onBoost = { on -> boosting = on && isSettled && running },
                        onSeek = { land(it) },
                        onRefused = { onMessage(seek.refusal()) },
                        paused = paused && isSettled,
                        poster = poster(item.entry),
                        firstFrame = isSettled && load?.firstFrame == true,
                        wait = if (isSettled) wait else PlaybackWait.NONE,
                        errorMsg = if (isSettled) errorMsg else "",
                        onTogglePause = { if (isSettled) paused = !paused },
                        onRetry = {
                            if (isSettled) {
                                if (usedOffline) skipOffline = true
                                retryToken++
                            }
                        },
                        onDoubleTap = { point ->
                            if (likeTarget != null && likes != null) {
                                likes.setLiked(likeTarget, true)
                                view.haptic(Haptic.CONFIRM)
                                if (bursts.size < 12) bursts.add(HeartBurst(System.nanoTime(), point.x, point.y, Random.nextFloat() * 50f - 25f, Heart))
                            }
                        },
                    )
                }
                is NasFeedItem.ImageAlbum -> NasImageAlbumPage(
                    connection = connection,
                    connKey = connKey,
                    imageLoader = imageLoader,
                    album = item,
                    privateMode = privateMode,
                    offlineUri = offlineUri,
                )
            }
        }

        bursts.forEach { burst -> key(burst.id) { HeartBurstItem(burst) { id -> bursts.removeAll { it.id == id } } } }
        BoostHint(boosting, prefs.holdSpeed.rateLabel(), Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 66.dp))
        AnimatedVisibility(!scrubbing && !boosting, enter = fadeIn(tween(160)), exit = fadeOut(tween(160))) {
            VideoHeader {
                ToolButton(AppIcons.Back, "返回", PureWhite, action = onClose)
                Text("${connection.name} · 短视频", color = PureWhite, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (video != null) ToolButton(if (prefs.muted) AppIcons.Muted else AppIcons.Sound,
                    if (prefs.muted) "取消静音" else "静音", PureWhite, action = onToggleMuted)
            }
        }
    }
}

@Composable
private fun BoxScope.NasCaption(bottom: Dp = 20.dp, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.align(Alignment.BottomStart).fillMaxWidth()
        .background(Brush.verticalGradient(listOf(Color.Transparent, PlayerBg.copy(.57f), PlayerBg.copy(.85f))))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(horizontal = pageGutter).padding(top = 64.dp, bottom = bottom), content = content)
}

@OptIn(UnstableApi::class)
@Composable
private fun NasShortVideoPage(
    entry: NasEntry,
    exoPlayer: ExoPlayer?,
    seek: SeekBarState?,
    transform: VideoTransform,
    streak: TapStreak,
    prefs: PlayerPrefs,
    boosting: Boolean,
    onBoost: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onRefused: () -> Unit,
    paused: Boolean,
    poster: String,
    firstFrame: Boolean,
    wait: PlaybackWait,
    errorMsg: String,
    onTogglePause: () -> Unit,
    onRetry: () -> Unit,
    onDoubleTap: (Offset) -> Unit,
) {
    val togglePause by rememberUpdatedState(onTogglePause)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val boost by rememberUpdatedState(onBoost)
    val fast by rememberUpdatedState(boosting)
    val view = LocalView.current
    val scrubbing = seek?.scrubbing == true
    val overlay = animateFloatAsState(if (boosting || scrubbing) 0f else 1f, tween(160), label = "浮层")
    Box(Modifier.fillMaxSize()) {
        // Gestures cover only the picture. As a parent of the progress bar they would claim its drags first.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (seek == null) Modifier else Modifier.playerGestures(errorMsg.isEmpty(), null, seek, prefs, transform,
                    pageOnly = true, boosting = { fast }, onSeek = onSeek))
                .pointerInput(entry.path, errorMsg, streak) {
                    if (errorMsg.isNotEmpty()) return@pointerInput
                    detectTapGestures(
                        onPress = { point ->
                            val again = streak.press()
                            try {
                                if (tryAwaitRelease() && again) doubleTap(point)
                            } finally { boost(false) }
                        },
                        onLongPress = {
                            view.haptic(Haptic.LONG)
                            boost(true)
                        },
                        onTap = { if (streak.tap()) togglePause() },
                        onDoubleTap = { point -> if (streak.doubleTap()) doubleTap(point) },
                    )
                },
        ) {
            if (exoPlayer != null) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView).apply {
                            setKeepContentOnPlayerReset(true)
                        }
                    },
                    update = { if (it.player !== exoPlayer) it.player = exoPlayer },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = transform.zoom
                        scaleY = transform.zoom
                        translationX = transform.offset.x
                        translationY = transform.offset.y
                    },
                )
            }
            PlaybackPoster(poster, entry.name, Modifier.matchParentSize(), visible = !firstFrame, contentScale = ContentScale.Fit)
        }

        val message = errorMsg.ifBlank {
            when (wait) {
                PlaybackWait.STARTUP_SLOW -> "等待首帧时间较长，请检查 NAS 网络"
                PlaybackWait.BUFFERING_SLOW -> "播放缓冲时间较长，请检查 NAS 网络"
                else -> ""
            }
        }
        if (message.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp)
                    .clip(posterShape)
                    .background(PlayerBg.copy(alpha = 0.7f))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = PureWhite, modifier = Modifier.size(32.dp))
                Spacer(Modifier.height(8.dp))
                Text(message, color = PureWhite, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onRetry) { Text("重试", color = Cyan) }
            }
        }
        PausedGlyph(paused && message.isEmpty() && !scrubbing)
        if (transform.hint.isNotEmpty()) Text(transform.hint, color = PureWhite, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.align(Alignment.Center).background(PlayerBg.copy(.76f), posterShape).padding(20.dp))

        NasCaption(seekBarTouch, Modifier.graphicsLayer { alpha = overlay.value }) {
            Text(
                text = entry.name,
                color = PureWhite,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PortraitProgress(seek, paused, loading = errorMsg.isEmpty() && wait != PlaybackWait.NONE, onSeek = onSeek, onRefused = onRefused)
    }
}

@Composable
private fun NasImageAlbumPage(
    connection: NasConnection,
    connKey: String,
    imageLoader: ImageLoader,
    album: NasFeedItem.ImageAlbum,
    privateMode: Boolean,
    offlineUri: suspend (NasEntry) -> String?,
) {
    val context = LocalContext.current
    val images = album.images
    val horizontalPager = rememberPagerState(pageCount = { images.size })

    Box(Modifier.fillMaxSize().background(PlayerBg)) {
        HorizontalPager(
            state = horizontalPager,
            modifier = Modifier.fillMaxSize(),
        ) { index ->
            val entry = images[index]
            var resolvedUrl by remember(connKey, entry.path, entry.modifiedMs) {
                mutableStateOf(
                    if (connection.protocol == NasProtocol.OPENLIST && entry.sign.isBlank()) ""
                    else when (connection.protocol) {
                        NasProtocol.WEBDAV -> NasUrls.webdavFileUrl(connection, entry.path)
                        NasProtocol.OPENLIST -> NasUrls.openListDirectUrl(connection, entry.path, entry.sign)
                        NasProtocol.SMB -> NasUrls.smbUri(connection, entry.path)
                    },
                )
            }
            var failed by remember(connKey, entry.path, entry.modifiedMs) { mutableStateOf(false) }
            var tries by remember(connKey, entry.path, entry.modifiedMs) { mutableIntStateOf(0) }
            LaunchedEffect(connKey, entry.path, entry.modifiedMs, tries) {
                try {
                    resolvedUrl = resolveNasMediaUrl(connection, entry, offlineUri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A direct address may still work. Without one, offer a retry instead of ending the app.
                    failed = resolvedUrl.isEmpty()
                }
            }
            if (failed) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("图片加载失败，请检查 NAS 网络", color = PureWhite, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { failed = false; tries++ }) { Text("重试", color = Cyan) }
                }
            } else if (resolvedUrl.isEmpty()) {
                Box(Modifier.fillMaxSize().skeleton().background(SurfaceVariant))
            } else {
                val request = remember(resolvedUrl, tries) {
                    ImageRequest.Builder(context)
                        .data(resolvedUrl)
                        .crossfade(true)
                        .apply {
                            if (tries > 0) {
                                memoryCachePolicy(CachePolicy.DISABLED)
                                diskCachePolicy(if (privateMode) CachePolicy.DISABLED else CachePolicy.WRITE_ONLY)
                            }
                        }
                        .build()
                }
                Box(Modifier.fillMaxSize().background(SurfaceVariant), contentAlignment = Alignment.Center) {
                    AsyncImage(
                        model = request,
                        imageLoader = imageLoader,
                        contentDescription = entry.name,
                        contentScale = ContentScale.Fit,
                        onSuccess = { failed = false },
                        onError = { failed = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        // Bottom caption + Douyin-style image indicator bar
        NasCaption {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(PlayerBg.copy(alpha = 0.55f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Rounded.Collections,
                        contentDescription = null,
                        tint = PureWhite,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "${horizontalPager.currentPage + 1} / ${images.size}",
                        color = PureWhite,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = album.title,
                    color = PureWhite,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val count = images.size.coerceAtMost(24)
                repeat(count) { i ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .drawBehind {
                                // Light passes from one segment to the next along with the finger.
                                val at = (horizontalPager.currentPage + horizontalPager.currentPageOffsetFraction) * count / images.size
                                val near = if (images.size <= 24) 1f - abs(at - i) else if (at.toInt() == i) 1f else 0f
                                drawRect(PureWhite.copy(alpha = mix(.3f, 1f, near)))
                            },
                    )
                }
            }
        }
    }
}
