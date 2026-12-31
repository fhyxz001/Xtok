package com.tw.downloader.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.tw.downloader.data.model.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay

internal enum class PlayerPanel { QUEUE, SPEED, MORE, OPTIONS, DELETE, MARKS, CAST }

internal fun Float.rateLabel() = "${toString().removeSuffix(".0")}×"

@Composable
internal fun PlayerControls(
    player: Player, entry: VideoEntry, page: Int, count: Int, vm: WaterfallViewModel,
    landscape: Boolean, playing: Boolean, onBack: () -> Unit, onRotate: () -> Unit,
    onPanel: (PlayerPanel) -> Unit, onPlay: () -> Unit, onLike: () -> Unit,
    onLock: () -> Unit, homeHeader: (@Composable () -> Unit)? = null,
) {
    val liked = vm.likes.isLiked(entry)
    val remote = !entry.isLocal && !entry.isNas && entry.provider != com.tw.downloader.data.download.XTOK_NAS_SOURCE
    val transfer = if (remote) vm.downloadProgress(entry.id) else null
    val muted = vm.playerPrefs.muted
    Box(Modifier.fillMaxSize()) {
        if (homeHeader != null && !landscape) homeHeader() else Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.65f), Color.Transparent)))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", PureWhite, action = onBack)
            if (!landscape) {
                Text("${page + 1} / $count", color = PureWhite, style = MaterialTheme.typography.titleSmall)
            } else {
                Box(Modifier.weight(1f)) {
                    Row(Modifier.clip(CircleShape).clickable { onPanel(PlayerPanel.QUEUE) }.heightIn(min = 48.dp)
                        .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, "播放列表", tint = PureWhite, modifier = Modifier.size(21.dp))
                        Text("  ${page + 1} / $count", style = MaterialTheme.typography.titleSmall, color = PureWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TextButton(onClick = { onPanel(PlayerPanel.SPEED) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text(vm.playerPrefs.playbackRate.rateLabel(), color = PureWhite)
                }
                ToolButton(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    if (muted) "取消静音" else "静音", PureWhite, action = vm::togglePlayerMuted)
                ToolButton(Icons.Rounded.Lock, "锁定播放操作", PureWhite, action = onLock)
                ToolButton(Icons.Rounded.MoreHoriz, "更多操作", PureWhite) { onPanel(PlayerPanel.MORE) }
            }
        }
        if (!landscape) {
            ShortVideoControls(player, entry, vm, onPanel, onRotate, onLike)
            return@Box
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.6f), Color.Black.copy(.85f))))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(top = 38.dp, bottom = 4.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(entry.title.ifBlank { "视频 ${entry.id}" }, color = PureWhite, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onPanel(PlayerPanel.MORE) })
                    if (transfer != null) Text("正在下载 ${transfer.percent.coerceIn(0, 100)}%  " +
                        if (transfer.bytesPerSec > 0) "${FormatUtils.fmtFileSize(transfer.bytesPerSec)}/s" else "",
                        style = MaterialTheme.typography.bodySmall, color = Accent)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ToolButton(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (liked) "取消喜欢" else "喜欢", if (liked) Heart else PureWhite, action = onLike)
                }
                if (remote) {
                    val state = vm.downloadState(entry.id, entry.urlCd)
                    if (vm.prefersNas(entry)) ToolButton(Icons.Rounded.CloudDownload, "下载到 NAS", PureWhite) {
                        vm.downloadOnNas(entry)
                    } else ToolButton(state.stage.icon, state.stage.action, PureWhite) { vm.downloadSingle(entry) }
                }
            }
            key(entry.src) { Timeline(player, entry, playing, landscape, onPlay, onRotate) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Timeline(player: Player, entry: VideoEntry, playing: Boolean, landscape: Boolean, onPlay: () -> Unit, onRotate: () -> Unit) {
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf((entry.durationSec ?: 0L) * 1000) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var seekable by remember { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0) duration = player.duration
            seekable = player.isCurrentMediaItemSeekable
            delay(240)
        }
    }
    val fraction = scrub ?: (position.toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        ToolButton(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "暂停" else "播放", PureWhite, action = onPlay)
        Text(FormatUtils.fmtDurationMs((duration * fraction).toLong()), style = MaterialTheme.typography.labelMedium,
            color = if (scrub != null) Accent else PureWhite)
        Slider(value = fraction, enabled = duration > 0 && seekable,
            onValueChange = { scrub = it }, onValueChangeFinished = {
                scrub?.let { position = (it * duration).toLong(); player.seekTo(position) }
                scrub = null
            }, modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
            thumb = { Box(Modifier.size(if (scrub == null) 10.dp else 16.dp).background(PureWhite, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(if (scrub == null) 3.dp else 5.dp).background(PureWhite.copy(.36f), CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Accent, CircleShape))
                }
            })
        Text(FormatUtils.fmtDurationMs(duration), style = MaterialTheme.typography.labelMedium, color = PureWhite)
        ToolButton(if (landscape) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (landscape) "退出横屏" else "横屏观看", PureWhite, action = onRotate)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueSheet(videos: List<VideoEntry>, page: Int, close: () -> Unit, choose: (Int) -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (page - 1).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = close, containerColor = BackgroundElevated,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text("播放列表 · ${videos.size}", style = MaterialTheme.typography.titleMedium, color = TextPrimary,
            modifier = Modifier.padding(start = 20.dp, bottom = 10.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .58f).dp), state = state) {
            itemsIndexed(videos) { index, video ->
                val selected = index == page
                Row(Modifier.fillMaxWidth().background(if (selected) Accent.copy(.08f) else Color.Transparent)
                    .clickable { choose(index) }.padding(horizontal = 18.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    VideoPoster(video.poster, Modifier.size(72.dp, 48.dp).clip(posterShape))
                    Text(video.title.ifBlank { video.id }, style = MaterialTheme.typography.titleSmall, color = if (selected) Accent else TextPrimary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                    if (selected) Icon(Icons.Rounded.Equalizer, "正在播放", tint = Accent)
                    else Text(FormatUtils.fmtDuration(video.durationSec), style = MaterialTheme.typography.bodySmall, color = TextTertiary)
                }
            }
        }
    }
}

@Composable
internal fun SpeedSheet(vm: WaterfallViewModel, close: () -> Unit) {
    ActionSheet("播放速度", close) {
        PLAYBACK_SPEEDS.forEach { speed ->
            val selected = speed == vm.playerPrefs.playbackRate
            ActionRow(if (selected) Icons.Rounded.Check else Icons.Rounded.Speed,
                if (speed == 1f) "1×  正常" else speed.rateLabel(), if (selected) Accent else TextPrimary) {
                vm.setPlayerRate(speed); close()
            }
        }
    }
}

@Composable
internal fun MoreSheet(entry: VideoEntry, vm: WaterfallViewModel, mode: PlayMode, onClose: () -> Unit, onClear: () -> Unit,
                       onMarks: () -> Unit, onPip: () -> Unit, onCast: () -> Unit,
                       onOptions: () -> Unit, usingLocal: Boolean, switchSource: (() -> Unit)?,
                       onCapture: () -> Unit, onDelete: () -> Unit, onSkip: () -> Unit) {
    val context = LocalContext.current
    val item = if (entry.isLocal || entry.isNas) null else vm.findOnline(entry)
    val clip = if (entry.isLocal || entry.isNas) null else vm.discovery.findClip(entry.id, entry.src)
    ActionSheet(entry.title.ifBlank { entry.id }, onClose) {
        if (com.tw.downloader.data.download.canDownloadOnNas(entry)) {
            ActionRow(Icons.Rounded.CloudDownload, "下载到 NAS") {
                if (vm.nasDownloads.address.isBlank()) vm.showNasDownloads() else vm.downloadOnNas(entry)
                onClose()
            }
            if (vm.prefersNas(entry)) ActionRow(Icons.Rounded.FileDownload, "下载到手机") {
                vm.downloadToPhone(entry); onClose()
            }
        }
        if (item != null && !item.downloaded) ActionRow(Icons.Rounded.VisibilityOff, if (item.ignored) "恢复显示" else "不感兴趣") {
            vm.toggleIgnore(item); onClose(); if (!item.ignored) onSkip()
        }
        ActionRow(Icons.Rounded.Bookmarks, "视频书签", detail = "${vm.library.state.marks[entry.likeKey].orEmpty().size} 个", onClick = onMarks)
        ActionRow(Icons.Rounded.PictureInPictureAlt, "画中画", onClick = onPip)
        ActionRow(Icons.Rounded.Cast, "投屏", onClick = onCast)
        ActionRow(Icons.Rounded.CropFree, "清屏", detail = "轻点画面恢复", onClick = onClear)
        ActionRow(Icons.Rounded.Tune, "播放方式、画面和手势", detail = mode.label, onClick = onOptions)
        if (switchSource != null) ActionRow(Icons.Rounded.SwapHoriz, "播放来源",
            detail = if (usingLocal) "本地 · 切换在线" else "在线 · 切换本地", onClick = switchSource)
        if (entry.tweetAccount.isNotBlank()) {
            val relation = vm.relation(entry.tweetAccount)
            val following = relation == AuthorRelation.FOLLOW
            val blocked = relation == AuthorRelation.BLOCK
            ActionRow(Icons.Rounded.PersonAdd, if (following) "取消关注" else "关注作者", detail = "@${entry.tweetAccount}") {
                vm.setAuthorRelation(entry.tweetAccount, if (following) AuthorRelation.NONE else AuthorRelation.FOLLOW); onClose()
            }
            if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) ActionRow(Icons.Rounded.Person, "作者主页") {
                openExternalUrl(context, entry.authorUrl); onClose()
            }
            ActionRow(Icons.Rounded.Block, if (blocked) "取消屏蔽" else "屏蔽作者") {
                vm.setAuthorRelation(entry.tweetAccount, if (blocked) AuthorRelation.NONE else AuthorRelation.BLOCK)
                onClose(); if (!blocked) onSkip()
            }
        }
        if (FormatUtils.safeHttpUrl(entry.tweetUrl) != null) ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "打开原帖") {
            openExternalUrl(context, entry.tweetUrl); onClose()
        } else if (clip != null) ActionRow(Icons.Rounded.Link,
            if (clip.clipId in vm.discovery.resolvingClipIds) "正在查询原帖…" else "查询 X 原帖链接") {
            vm.discovery.resolveClipSource(clip, vm::showToast)
        } else if (item != null && item.urlCd.isNotEmpty()) ActionRow(Icons.Rounded.Link,
            if (entry.id in vm.resolvingSourceIds) "正在查询来源…" else "查询来源") { vm.resolveSource(item) }
        if (entry.isLocal) {
            ActionRow(Icons.Rounded.PhotoCamera, "将当前画面设为封面", onClick = onCapture)
            ActionRow(Icons.Rounded.DeleteOutline, "删除本地文件", Error, onClick = onDelete)
        }
        Text("上下滑切换视频，双击喜欢。竖屏长按中间打开菜单，长按两侧 ${vm.playerPrefs.holdSpeed.rateLabel()} 播放。点击首页顶部标签切换频道，拖动底部进度条定位。", style = MaterialTheme.typography.bodySmall,
            color = TextTertiary, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackOptionsSheet(vm: WaterfallViewModel, landscape: Boolean, currentMode: PlayMode = vm.playerPrefs.mode,
                                  onModeChosen: () -> Unit = {}, close: () -> Unit) {
    val prefs = vm.playerPrefs
    var wide by remember { mutableStateOf(landscape) }
    ActionSheet("播放设置", close) {
        @Composable fun choices(label: String, content: @Composable FlowRowScope.() -> Unit) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = TextSecondary,
                modifier = Modifier.padding(start = 20.dp, top = 12.dp))
            FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
        }
        choices("播放方式") {
            PlayMode.entries.forEach { mode ->
                FilterChipPill(mode.label, mode == currentMode) { onModeChosen(); vm.updatePlayerPrefs(prefs.copy(mode = mode)) }
            }
        }
        choices("重新打开视频时") {
            ResumePolicy.entries.forEach { policy ->
                FilterChipPill(policy.label, prefs.resumePolicy == policy) { vm.updatePlayerPrefs(prefs.copy(resumePolicy = policy)) }
            }
        }
        choices("长按临时倍速 · 松开恢复") {
            HOLD_SPEEDS.forEach { speed ->
                FilterChipPill(speed.rateLabel(), prefs.holdSpeed == speed) { vm.updatePlayerPrefs(prefs.copy(holdSpeed = speed)) }
            }
        }
        choices("画面比例 · 横竖屏分别记忆") {
            FilterChipPill("竖屏", !wide) { wide = false }
            FilterChipPill("横屏", wide) { wide = true }
        }
        FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VideoFit.entries.forEach { fit ->
                FilterChipPill(fit.label, fit == if (wide) prefs.landscapeFit else prefs.portraitFit) {
                    vm.updatePlayerPrefs(if (wide) prefs.copy(landscapeFit = fit) else prefs.copy(portraitFit = fit))
                }
            }
        }
        choices("播放手势 · 首页竖屏仅上下滑换视频") {
            FilterChipPill("横滑进度", prefs.seekGesture) { vm.updatePlayerPrefs(prefs.copy(seekGesture = !prefs.seekGesture)) }
            FilterChipPill("左侧亮度", prefs.brightnessGesture) { vm.updatePlayerPrefs(prefs.copy(brightnessGesture = !prefs.brightnessGesture)) }
            FilterChipPill("右侧音量", prefs.volumeGesture) { vm.updatePlayerPrefs(prefs.copy(volumeGesture = !prefs.volumeGesture)) }
            FilterChipPill("双指缩放", prefs.zoomGesture) { vm.updatePlayerPrefs(prefs.copy(zoomGesture = !prefs.zoomGesture)) }
        }
        choices("滑动灵敏度") {
            listOf(.5f, 1f, 1.5f, 2f).forEach { factor ->
                FilterChipPill(factor.rateLabel(), factor == prefs.sensitivity) { vm.updatePlayerPrefs(prefs.copy(sensitivity = factor)) }
            }
        }
    }
}
