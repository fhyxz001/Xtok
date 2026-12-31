package com.tw.downloader.ui.components

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.tw.downloader.PreviewPolicy
import com.tw.downloader.R
import com.tw.downloader.TwApp
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.*
import com.tw.downloader.data.player.PlaybackLoad
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.*

private val LocalPreview = staticCompositionLocalOf<Preview?> { null }

/** Exactly one muted player for the entire grid, never sharing the main player's state or history. */
@androidx.annotation.OptIn(UnstableApi::class)
private class Preview(val app: TwApp, val vm: WaterfallViewModel, val nas: NasViewModel, val scope: CoroutineScope) {
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var owner by mutableStateOf<Any?>(null)
    private var loading: Job? = null
    private var remote = false
    private var analytics: AnalyticsListener? = null
    var load by mutableStateOf<PlaybackLoad?>(null)
        private set
    var player by mutableStateOf<ExoPlayer?>(null)
        private set
    fun active(token: Any) = owner === token
    private fun wifi() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    fun stop() {
        loading?.cancel()
        owner = null
        load = null
        analytics?.let { player?.removeAnalyticsListener(it) }
        analytics = null
        player?.stop()
        player?.clearMediaItems()
    }
    fun release() { stop(); player?.release(); player = null }
    fun start(token: Any, video: VideoEntry) {
        stop()
        owner = token
        val request = PlaybackLoad()
        load = request
        fun current() = active(token) && load === request
        loading = scope.launch(CoroutineExceptionHandler { _, _ ->
            if (current()) { stop(); vm.showToast("暂时无法预览此视频") }
        }) {
            val cached = when {
                video.isLocal -> video.src
                video.isNas -> nas.media.offlineUri(video)
                else -> vm.localSource(video.id, video.urlCd)
            }
            ensureActive()
            if (!current()) return@launch
            remote = cached == null
            if (remote && app.personal.previews == PreviewPolicy.WIFI && !wifi()) {
                stop(); vm.showToast("动态预览仅在 Wi-Fi 下启用"); return@launch
            }
            val source = if (remote && video.isNas) {
                val conn = nas.connections.find { it.sourceKey() == video.nasSourceKey && !it.needsPassword }
                if (conn == null) { stop(); vm.showToast("NAS 连接不可用"); return@launch }
                NasPlayback.createDataSourceFactory(app, conn, true)
            } else VideoCacheManager.playbackFactory(app, app.repo.getPlaybackClient(), true)
            val media = DefaultMediaSourceFactory(DefaultDataSource.Factory(app, source))
                .createMediaSource(MediaItem.Builder().setUri(cached ?: video.src).setMediaId(request.mediaId).build())
            val instance = player ?: ExoPlayer.Builder(app).build().also {
                player = it
                it.volume = 0f
                it.repeatMode = Player.REPEAT_MODE_ONE
            }
            val listener = object : AnalyticsListener {
                override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                    if (current() && request.matches(eventTime)) request.rendered(renderTimeMs)
                }

                override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                    if (current() && request.matches(eventTime)) {
                        stop()
                        vm.showToast("暂时无法预览此视频")
                    }
                }
            }
            analytics = listener
            instance.addAnalyticsListener(listener)
            instance.setMediaSource(media)
            request.preparedAt = SystemClock.elapsedRealtime()
            instance.prepare()
            instance.play()
            delay(12_000)
            if (current()) stop()
        }
    }
    fun watchNetwork(): () -> Unit {
        val callback = object : ConnectivityManager.NetworkCallback() {
            fun check() { scope.launch { if (remote && app.personal.previews == PreviewPolicy.WIFI && !wifi()) stop() } }
            override fun onLost(network: Network) = check()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = check()
        }
        connectivity.registerDefaultNetworkCallback(callback)
        return { connectivity.unregisterNetworkCallback(callback) }
    }
}

@Composable
internal fun PreviewHost(vm: WaterfallViewModel, nas: NasViewModel, route: String, content: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as TwApp
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val preview = remember { Preview(app, vm, nas, scope) }
    DisposableEffect(route, lifecycle, app.personal.previews) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) preview.release() }
        lifecycle.addObserver(observer)
        val unregister = preview.watchNetwork()
        onDispose { unregister(); lifecycle.removeObserver(observer); preview.release() }
    }
    CompositionLocalProvider(LocalPreview provides preview.takeUnless { app.personal.previews == PreviewPolicy.OFF }, content = content)
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun BoxScope.PosterPreview(video: VideoEntry, version: Long = 0L, enabled: Boolean = true) {
    val preview = LocalPreview.current.takeIf { enabled }
    if (preview == null) {
        PlaybackPoster(video.poster, video.posterTitle(), Modifier.matchParentSize(), version = version, discoveryKey = video.likeKey)
        return
    }
    val token = remember(video.likeKey) { Any() }
    val active = preview.active(token)
    DisposableEffect(token) { onDispose { if (preview.active(token)) preview.stop() } }
    if (active) {
        AndroidView(factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView).apply {
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
        }, modifier = Modifier.matchParentSize().onGloballyPositioned {
            if (it.boundsInWindow().isEmpty && preview.active(token)) preview.stop()
        }, update = { it.player = preview.player }, onRelease = { it.player = null })
    }
    PlaybackPoster(video.poster, video.posterTitle(), Modifier.matchParentSize(),
        visible = !active || preview.load?.firstFrame != true, version = version, discoveryKey = video.likeKey)
    IconButton(onClick = { if (active) preview.stop() else preview.start(token, video) },
        modifier = Modifier.align(Alignment.CenterStart).size(44.dp).pointerInput(token) {
            detectDragGesturesAfterLongPress(onDragStart = { preview.start(token, video) }, onDrag = { change, delta ->
                change.consume()
                val player = preview.player
                if (player != null && preview.active(token) && player.duration > 0) {
                    player.seekTo((player.currentPosition + (player.duration * delta.x / (size.width * 4)).toLong()).coerceIn(0L, player.duration))
                }
            })
        }) {
        Icon(if (active) Icons.Rounded.Stop else Icons.Rounded.MotionPhotosOn,
            if (active) "停止预览" else "静音预览，长按横拖定位", tint = Color.White,
            modifier = Modifier.size(28.dp).background(Color.Black.copy(.55f), CircleShape).padding(5.dp))
    }
}
