package com.tw.downloader.ui.screens

import android.os.SystemClock
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import coil.request.ImageRequest
import com.tw.downloader.R
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasEntry
import com.tw.downloader.data.nas.NasPlayback
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.NasUrls
import com.tw.downloader.data.nas.OpenListAuth
import com.tw.downloader.data.nas.sourceKey
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.PlaybackLoad
import com.tw.downloader.data.player.StartupSource
import com.tw.downloader.ui.components.AppIcons
import com.tw.downloader.ui.components.HeartBurst
import com.tw.downloader.ui.components.HeartBurstItem
import com.tw.downloader.ui.components.PlaybackPoster
import com.tw.downloader.ui.components.PlaybackWait
import com.tw.downloader.ui.components.ToolButton
import com.tw.downloader.ui.components.pageGutter
import com.tw.downloader.ui.components.posterShape
import com.tw.downloader.ui.components.rememberPlaybackWait
import com.tw.downloader.ui.theme.Cyan
import com.tw.downloader.ui.theme.Heart
import com.tw.downloader.ui.theme.PlayerBg
import com.tw.downloader.ui.theme.PureWhite
import com.tw.downloader.ui.theme.SurfaceVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
            }
    }

    // Origin-scoped ImageLoader for album photos so OpenList login tokens work and never leak across redirects.
    val imageLoader = remember(connKey) {
        ImageLoader.Builder(context)
            .okHttpClient(OpenListAuth.originScopedClient(connection, readTimeoutSec = 30, followRedirects = true))
            .build()
    }
    DisposableEffect(imageLoader) {
        onDispose { imageLoader.shutdown() }
    }

    var visible by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    var paused by remember(settledPage) { mutableStateOf(false) }
    val video = (activeItem as? NasFeedItem.Video)?.entry
    var retryToken by remember(settledPage, video) { mutableIntStateOf(0) }
    val attempt = retryToken
    var opened by remember { mutableStateOf(false) }
    val load = remember(exoPlayer, settledPage, video, attempt) {
        video?.let { PlaybackLoad(if (!opened) initialCommittedAt ?: SystemClock.elapsedRealtime() else SystemClock.elapsedRealtime()) }
    }
    SideEffect { opened = true }
    val latestLoad by rememberUpdatedState(load)
    val latestRouteActive by rememberUpdatedState(routeActive)
    val errorMsg = load?.error.orEmpty()
    val wait = rememberPlaybackWait(load, visible && !paused && routeActive)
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
                load.error = when (error.errorCode) {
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
        }
        exoPlayer.addAnalyticsListener(analytics)
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeAnalyticsListener(analytics)
            exoPlayer.removeListener(listener)
        }
    }

    DisposableEffect(lifecycle, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    visible = false
                    exoPlayer.pause()
                }
                Lifecycle.Event.ON_START -> {
                    visible = true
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
            val url = resolveNasMediaUrl(connection, video, offlineUri)
            ensureActive()
            if (!current()) return@LaunchedEffect
            load.resolvedAt = SystemClock.elapsedRealtime()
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

    val prepared = load?.preparedAt != null
    LaunchedEffect(exoPlayer, load, prepared, visible, paused, errorMsg, routeActive) {
        exoPlayer.playWhenReady = prepared && routeActive && visible && !paused && errorMsg.isEmpty()
    }

    Box(Modifier.fillMaxSize().background(PlayerBg)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 0,
        ) { page ->
            val isSettled = page == settledPage
            when (val item = items[page]) {
                is NasFeedItem.Video -> {
                    val likeTarget = videoEntry(item.entry)
                    NasShortVideoPage(
                        entry = item.entry,
                        exoPlayer = if (isSettled) exoPlayer else null,
                        paused = paused && isSettled,
                        poster = poster(item.entry),
                        firstFrame = isSettled && load?.firstFrame == true,
                        wait = if (isSettled) wait else PlaybackWait.NONE,
                        errorMsg = if (isSettled) errorMsg else "",
                        onTogglePause = { if (isSettled) paused = !paused },
                        onRetry = { if (isSettled) retryToken++ },
                        onDoubleTap = { point ->
                            if (likeTarget != null && likes != null) {
                                likes.setLiked(likeTarget, true)
                                bursts.add(HeartBurst(System.nanoTime(), point.x, point.y, Random.nextFloat() * 30f - 15f, Heart))
                            }
                        },
                    )
                }
                is NasFeedItem.ImageAlbum -> NasImageAlbumPage(
                    connection = connection,
                    connKey = connKey,
                    imageLoader = imageLoader,
                    album = item,
                    offlineUri = offlineUri,
                )
            }
        }

        bursts.forEach { burst -> key(burst.id) { HeartBurstItem(burst) { id -> bursts.removeAll { it.id == id } } } }
        VideoHeader {
            ToolButton(AppIcons.Back, "返回", PureWhite, action = onClose)
            Text("${connection.name} · 短视频", color = PureWhite, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun BoxScope.NasCaption(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
        .background(Brush.verticalGradient(listOf(Color.Transparent, PlayerBg.copy(.57f), PlayerBg.copy(.85f))))
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(horizontal = pageGutter).padding(top = 64.dp, bottom = 20.dp), content = content)
}

@OptIn(UnstableApi::class)
@Composable
private fun NasShortVideoPage(
    entry: NasEntry,
    exoPlayer: ExoPlayer?,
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
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(entry.path, errorMsg) {
                detectTapGestures(
                    onTap = { if (errorMsg.isEmpty()) togglePause() },
                    onDoubleTap = { point -> if (errorMsg.isEmpty()) doubleTap(point) },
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
                modifier = Modifier.fillMaxSize(),
            )
        }
        PlaybackPoster(poster, entry.name, Modifier.matchParentSize(), visible = !firstFrame, contentScale = ContentScale.Fit)

        if (errorMsg.isEmpty() && (wait == PlaybackWait.STARTING || wait == PlaybackWait.BUFFERING)) {
            CircularProgressIndicator(
                color = Cyan,
                strokeWidth = 3.dp,
                modifier = Modifier.align(Alignment.Center).size(if (wait == PlaybackWait.BUFFERING) 24.dp else 36.dp),
            )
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
        } else if (paused) {
            PausedGlyph()
        }

        NasCaption {
            Text(
                text = entry.name,
                color = PureWhite,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun NasImageAlbumPage(
    connection: NasConnection,
    connKey: String,
    imageLoader: ImageLoader,
    album: NasFeedItem.ImageAlbum,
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
            LaunchedEffect(connKey, entry.path, entry.modifiedMs) {
                resolvedUrl = resolveNasMediaUrl(connection, entry, offlineUri)
            }
            if (resolvedUrl.isEmpty()) {
                Box(Modifier.fillMaxSize().background(SurfaceVariant))
            } else {
                val request = remember(resolvedUrl) {
                    ImageRequest.Builder(context)
                        .data(resolvedUrl)
                        .crossfade(true)
                        .build()
                }
                Box(Modifier.fillMaxSize().background(SurfaceVariant), contentAlignment = Alignment.Center) {
                    AsyncImage(
                        model = request,
                        imageLoader = imageLoader,
                        contentDescription = entry.name,
                        contentScale = ContentScale.Fit,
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
                val activeDot = if (images.size <= 24) horizontalPager.currentPage
                else (horizontalPager.currentPage * count) / images.size
                repeat(count) { i ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(2.5.dp)
                            .clip(CircleShape)
                            .background(if (i == activeDot) PureWhite else PureWhite.copy(alpha = 0.3f)),
                    )
                }
            }
        }
    }
}
