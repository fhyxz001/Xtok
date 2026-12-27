package com.tw.downloader.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.tw.downloader.R
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.ui.components.FilterChipPill
import com.tw.downloader.ui.components.IconCircleButton
import com.tw.downloader.ui.components.openExternalUrl
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay

/**
 * Minimal immersive player: single persistent TextureView (no surface churn on swipe),
 * poster overlay until first frame renders, 300ms startup buffer, disk cache + neighbor prefetch.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    videos: List<VideoEntry>,
    initialIndex: Int,
    vm: WaterfallViewModel,
    onBack: () -> Unit,
    onNeedMore: () -> Unit = {},
) {
    val context = LocalContext.current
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
    val exoPlayer = remember(playbackClient) {
        val dsFactory = DefaultDataSource.Factory(
            context,
            VideoCacheManager.createCacheDataSourceFactory(context, playbackClient),
        )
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
    var renderedSrc by remember { mutableStateOf<String?>(null) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var dragPos by remember { mutableFloatStateOf(-1f) }
    var playerError by remember { mutableStateOf("") }
    var isLandscape by remember { mutableStateOf(false) }
    var showMore by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val playerListener = remember(exoPlayer) {
        object : Player.Listener {
            override fun onRenderedFirstFrame() {
                renderedSrc = exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                playerError = ""
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playerError = "加载失败，点击重试"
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
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    // Persist playback prefs without recreating player
    LaunchedEffect(vm.playerPrefs, exoPlayer) {
        exoPlayer.volume = if (vm.playerPrefs.muted) 0f else 1f
        exoPlayer.repeatMode = if (vm.playerPrefs.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exoPlayer.setPlaybackSpeed(vm.playerPrefs.playbackRate)
    }

    // Load media on settled page
    val settledPage = pagerState.settledPage
    LaunchedEffect(settledPage, videos, exoPlayer) {
        val entry = videos.getOrNull(settledPage) ?: return@LaunchedEffect
        val currentUri = exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
        if (currentUri != entry.src) {
            renderedSrc = null
            playerError = ""
            exoPlayer.setMediaItem(ExoMediaItem.Builder().setUri(entry.src).build(), C.TIME_UNSET)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        } else {
            exoPlayer.playWhenReady = true
        }
        if (!entry.isLocal && settledPage >= videos.size - 4) onNeedMore()
    }

    // Prefetch next/previous video heads early (currentPage changes mid-swipe)
    LaunchedEffect(pagerState.currentPage, videos) {
        val cur = pagerState.currentPage
        val neighbors = listOfNotNull(
            videos.getOrNull(cur + 1),
            videos.getOrNull(cur - 1),
            videos.getOrNull(cur + 2),
        ).filter { !it.isLocal }.map { it.src }
        vm.prefetchVideoHeads(neighbors)
    }

    // Delay spinner to avoid flash on instant cache hits
    LaunchedEffect(isBuffering) {
        if (isBuffering) {
            delay(500)
            showBuffering = true
        } else {
            showBuffering = false
        }
    }

    var showSlowLoading by remember { mutableStateOf(false) }
    val activeSrc = videos.getOrNull(settledPage)?.src
    LaunchedEffect(activeSrc, renderedSrc, playerError) {
        if (renderedSrc != activeSrc && playerError.isEmpty()) {
            delay(1200)
            showSlowLoading = true
        } else {
            showSlowLoading = false
        }
    }

    // Progress ticker
    LaunchedEffect(exoPlayer, settledPage) {
        while (true) {
            if (dragPos < 0f) positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            durationMs = exoPlayer.duration.takeIf { it > 0 } ?: 0L
            isPlaying = exoPlayer.isPlaying
            delay(200)
        }
    }

    BackHandler { onBack() }

    fun togglePlay() {
        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
        isPlaying = exoPlayer.isPlaying
    }

    fun toggleLandscape() {
        isLandscape = !isLandscape
        activity?.requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Persistent player surface underneath pager pages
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

        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { page ->
            val entry = videos.getOrNull(page) ?: return@VerticalPager
            val isPlayerPage = (page == settledPage)
            val frameReady = isPlayerPage && renderedSrc == entry.src && playerError.isEmpty()

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (frameReady) Color.Transparent else Color.Black)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        if (playerError.isNotEmpty() && isPlayerPage) {
                            playerError = ""
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = true
                        } else {
                            togglePlay()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Cover stays up until first frame of THIS video is rendered (zero black flash)
                if (!frameReady) {
                    AsyncImage(
                        model = entry.poster.ifEmpty { null },
                        contentDescription = entry.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }

                if (page == pagerState.currentPage) {
                    if ((showBuffering && frameReady) || showSlowLoading) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 150.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .padding(10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                    if (playerError.isNotEmpty() && isPlayerPage) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(playerError, color = PureWhite, fontSize = 14.sp)
                        }
                    } else if (!isPlaying && frameReady) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.35f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Outlined.PlayArrow,
                                contentDescription = "播放",
                                tint = PureWhite,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                }
            }
        }

        // ── Top bar ──
        val topBarBg = if (isLandscape) Color.Black.copy(alpha = 0.25f) else Color.Transparent
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isLandscape) Modifier else Modifier.statusBarsPadding())
                .background(topBarBg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "返回",
                tint = PureWhite,
                modifier = Modifier
                    .size(30.dp)
                    .clickable(onClick = onBack)
                    .padding(4.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.4f))
                        .clickable { vm.cyclePlayerRate() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${vm.playerPrefs.playbackRate}X",
                        color = PureWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                IconCircleButton(
                    onClick = { toggleLandscape() },
                    size = 34.dp,
                    backgroundColor = Color.Black.copy(alpha = 0.4f),
                ) {
                    Icon(
                        if (isLandscape) Icons.Outlined.ScreenLockPortrait else Icons.Outlined.ScreenRotation,
                        contentDescription = "旋转",
                        tint = PureWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconCircleButton(
                    onClick = { vm.togglePlayerMuted() },
                    size = 34.dp,
                    backgroundColor = Color.Black.copy(alpha = 0.4f),
                ) {
                    Icon(
                        if (vm.playerPrefs.muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = "静音",
                        tint = PureWhite,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // ── Bottom info + actions + seek bar ──
        val curEntry = videos.getOrNull(pagerState.currentPage) ?: videos.first()
        val isDownloading = curEntry.id in vm.downloadingIds
        val progress = vm.downloadProgressMap[curEntry.id] ?: 0
        val speed = vm.downloadSpeedMap[curEntry.id] ?: 0L
        val isDownloaded = !curEntry.isLocal && (curEntry.id in vm.downloadedIds || vm.items.find { it.id == curEntry.id }?.downloaded == true)

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                    ),
                )
                .navigationBarsPadding()
                .padding(horizontal = 14.dp)
                .padding(top = 36.dp, bottom = 4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = curEntry.title,
                        color = PureWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = when {
                        curEntry.tweetAccount.isNotEmpty() -> "@${curEntry.tweetAccount}"
                        curEntry.durationSec != null -> FormatUtils.fmtDuration(curEntry.durationSec)
                        else -> ""
                    }
                    if (sub.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(sub, color = TextSecondary, fontSize = 12.sp, maxLines = 1)
                    }
                    if (isDownloading) {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LinearProgressIndicator(
                                progress = { (progress / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.width(120.dp).height(3.dp),
                                color = Accent,
                                trackColor = Color.White.copy(alpha = 0.2f),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (speed > 0) "$progress% · ${FormatUtils.fmtFileSize(speed)}/s" else "$progress%",
                                color = AccentCyan,
                                fontSize = 11.sp,
                            )
                        }
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!curEntry.isLocal) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(contentAlignment = Alignment.Center) {
                                IconCircleButton(
                                    onClick = { vm.downloadSingle(curEntry) },
                                    size = 42.dp,
                                    backgroundColor = if (isDownloading) Color(0x55FE2C55) else Color(0x33000000),
                                ) {
                                    Icon(
                                        when {
                                            isDownloading -> Icons.Outlined.Close
                                            isDownloaded -> Icons.Outlined.Check
                                            else -> Icons.Outlined.Download
                                        },
                                        contentDescription = if (isDownloading) "取消下载" else "下载",
                                        tint = if (isDownloaded) Success else PureWhite,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }
                                if (isDownloading) {
                                    CircularProgressIndicator(
                                        progress = { (progress / 100f).coerceIn(0f, 1f) },
                                        color = Accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(46.dp),
                                    )
                                }
                            }
                            Text(
                                text = when {
                                    isDownloading -> "${progress}%"
                                    isDownloaded -> "已存"
                                    else -> "下载"
                                },
                                color = if (isDownloading) PureWhite else TextSecondary,
                                fontSize = 10.sp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconCircleButton(
                            onClick = { showMore = true },
                            size = 42.dp,
                            backgroundColor = Color(0x33000000),
                        ) {
                            Icon(Icons.Outlined.MoreHoriz, "更多", tint = PureWhite)
                        }
                        Text("更多", color = TextSecondary, fontSize = 10.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }

            // Seek bar
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    FormatUtils.fmtDurationMs(positionMs),
                    color = TextSecondary,
                    fontSize = 10.sp,
                    modifier = Modifier.width(38.dp),
                )
                Slider(
                    value = if (dragPos >= 0f) dragPos else if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                    onValueChange = { frac ->
                        dragPos = frac
                        positionMs = (frac * durationMs).toLong()
                    },
                    onValueChangeFinished = {
                        if (durationMs > 0 && dragPos >= 0f) {
                            exoPlayer.seekTo((dragPos * durationMs).toLong())
                            positionMs = (dragPos * durationMs).toLong()
                        }
                        dragPos = -1f
                    },
                    modifier = Modifier.weight(1f).height(22.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = PureWhite,
                        activeTrackColor = Accent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f),
                    ),
                )
                Text(
                    FormatUtils.fmtDurationMs(durationMs),
                    color = TextSecondary,
                    fontSize = 10.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.width(38.dp),
                )
            }
        }
    }

    // ── Simple More Sheet ──
    if (showMore) {
        val entry = videos.getOrNull(pagerState.currentPage) ?: return@PlayerScreen
        ModalBottomSheet(
            onDismissRequest = { showMore = false },
            containerColor = Surface,
            contentColor = PureWhite,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
            ) {
                Text("播放设置", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = PureWhite)
                Spacer(Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("循环播放", color = TextPrimary, fontSize = 14.sp)
                    Switch(
                        checked = vm.playerPrefs.loop,
                        onCheckedChange = { vm.togglePlayerLoop() },
                        colors = SwitchDefaults.colors(checkedTrackColor = Accent),
                    )
                }

                Spacer(Modifier.height(12.dp))
                Text("倍速", color = TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1f, 1.25f, 1.5f, 2f).forEach { rate ->
                        FilterChipPill(
                            label = "${rate}X",
                            active = kotlin.math.abs(vm.playerPrefs.playbackRate - rate) < 0.01f,
                            onClick = { vm.setPlayerRate(rate) },
                        )
                    }
                }

                HorizontalDivider(color = Border, modifier = Modifier.padding(vertical = 16.dp))

                if (!entry.isLocal) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (entry.tweetUrl.isNotEmpty()) {
                                    openExternalUrl(context, entry.tweetUrl)
                                    showMore = false
                                } else {
                                    vm.items.find { it.id == entry.id }?.let { vm.resolveSource(it) }
                                }
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (entry.tweetUrl.isNotEmpty()) "打开原帖"
                            else if (entry.id in vm.resolvingSourceIds) "正在获取原帖…"
                            else "获取原帖链接",
                            color = TextPrimary,
                            fontSize = 14.sp,
                        )
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = TextSecondary, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "复制播放链接",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("video_url", entry.src))
                                showMore = false
                            }
                            .padding(vertical = 12.dp),
                    )
                } else {
                    Text(
                        text = "截取当前帧为封面",
                        color = TextPrimary,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                vm.captureLocalCover(entry.id, entry.src, positionMs)
                                showMore = false
                            }
                            .padding(vertical = 12.dp),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "删除此本地视频",
                        color = Accent,
                        fontSize = 14.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDeleteConfirm = true }
                            .padding(vertical = 12.dp),
                    )
                }
            }
        }
    }

    if (showDeleteConfirm) {
        val entry = videos.getOrNull(pagerState.currentPage)
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除视频", color = PureWhite) },
            text = { Text("确定从设备删除该视频？", color = TextSecondary, fontSize = 13.sp) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    if (entry != null) {
                        vm.localItems.find { it.id == entry.id }?.let { vm.deleteLocalItems(listOf(it)) }
                    }
                    showMore = false
                }) { Text("删除", color = Accent) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消", color = TextSecondary) }
            },
            containerColor = Surface,
        )
    }
}
