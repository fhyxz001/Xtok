package com.tw.downloader.ui.screens

import android.content.Intent
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.tw.downloader.R
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.repository.FAVORITES
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay

private val captionShadow = Shadow(Color.Black.copy(.7f), blurRadius = 6f)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.ShortVideoControls(
    player: Player, entry: VideoEntry, vm: WaterfallViewModel, playing: Boolean,
    panel: (PlayerPanel) -> Unit, rotate: () -> Unit, onLike: () -> Unit,
) {
    val context = LocalContext.current
    val handle = entry.tweetAccount.trimStart('@')
    val remote = !entry.isLocal && !entry.isNas
    val liked = vm.likes.isLiked(entry)
    val starred = vm.library.state[FAVORITES]?.contains(entry) == true
    val saved = remote && vm.isDownloaded(entry.id, entry.urlCd)
    val transfer = if (remote) vm.downloadProgress(entry.id) else null
    val post = FormatUtils.safeHttpUrl(entry.tweetUrl)
    val share = post ?: entry.src.takeIf {
        remote && (it.startsWith("https://video.twimg.com/") || it.startsWith("https://twiclip.app/media/video/"))
    }
    val clip = if (remote && post == null) vm.discovery.findClip(entry.id, entry.src) else null
    val source = if (remote && post == null && clip == null && entry.urlCd.isNotBlank()) vm.items.find { it.id == entry.id } else null
    val short = LocalConfiguration.current.screenHeightDp < 680
    val author = when {
        handle.isNotEmpty() -> "@$handle"
        entry.isNas -> "NAS 视频"
        entry.isLocal -> "本地视频"
        else -> "在线视频"
    }
    val muted = vm.playerPrefs.muted
    var expanded by remember(entry.likeKey) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(230.dp).align(Alignment.BottomCenter).background(
        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(.1f), Color.Black.copy(.65f)))))
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 14.dp, end = 68.dp, bottom = 36.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(author, color = PureWhite, style = MaterialTheme.typography.titleMedium.copy(shadow = captionShadow),
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).clickable {
                        if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) openExternalUrl(context, entry.authorUrl)
                        else panel(PlayerPanel.MORE)
                    })
                val age = FormatUtils.fmtRelativeTime(entry.postedAt)
                if (age.isNotEmpty()) Text("  ·  $age", color = PureWhite.copy(.82f), style = MaterialTheme.typography.bodySmall)
            }
            if (entry.title.isNotBlank() && entry.title != author) Text(entry.title, color = PureWhite, maxLines = if (expanded) 6 else 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium.copy(shadow = captionShadow, lineHeight = 20.sp),
                modifier = Modifier.clickable { expanded = !expanded }.padding(top = 4.dp))
            Row(Modifier.fillMaxWidth().height(38.dp).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::togglePlayerMuted, modifier = Modifier.size(34.dp)) {
                    Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        if (muted) "取消静音" else "静音", tint = PureWhite.copy(.92f), modifier = Modifier.size(19.dp))
                }
                val stats = when {
                    transfer != null -> "下载 ${transfer.percent}%"
                    entry.pv != null -> "${FormatUtils.fmtCount(entry.pv)} 播放"
                    else -> vm.playerPrefs.playbackRate.rateLabel()
                }
                Text(stats, color = PureWhite.copy(.88f), style = MaterialTheme.typography.labelMedium.copy(shadow = captionShadow),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).clickable { panel(PlayerPanel.SPEED) })
                if (remote) IconButton(onClick = {
                    if (saved) vm.showToast("已保存在本地") else vm.downloadSingle(entry)
                }, modifier = Modifier.size(34.dp)) {
                    Icon(when {
                        saved -> Icons.Rounded.DownloadDone
                        transfer != null -> Icons.Rounded.Pause
                        else -> Icons.Rounded.FileDownload
                    }, if (saved) "已下载" else if (transfer != null) "暂停下载" else "下载视频",
                        tint = if (saved) Cyan else PureWhite.copy(.92f), modifier = Modifier.size(19.dp))
                }
                IconButton(onClick = rotate, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.Fullscreen, "横屏观看", tint = PureWhite.copy(.92f), modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = { panel(PlayerPanel.MORE) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.MoreHoriz, "更多操作", tint = PureWhite.copy(.92f), modifier = Modifier.size(20.dp))
                }
            }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 44.dp).width(54.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 8.dp)) {
            if (handle.isNotEmpty()) {
                val followed = vm.relation(handle) == AuthorRelation.FOLLOW
                Box(Modifier.size(48.dp, 54.dp), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.size(42.dp).clip(CircleShape).background(Color(0xFF272830))
                        .border(1.5.dp, PureWhite, CircleShape).clickable(onClickLabel = "作者主页") {
                            if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) openExternalUrl(context, entry.authorUrl)
                            else panel(PlayerPanel.MORE)
                        }, Alignment.Center) {
                        Text(handle.take(1).uppercase(), color = PureWhite, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    }
                    if (!followed) Box(Modifier.align(Alignment.BottomCenter).size(32.dp, 24.dp)
                        .clickable(role = Role.Button, onClickLabel = "关注 $handle") { vm.setAuthorRelation(handle, AuthorRelation.FOLLOW) }, Alignment.Center) {
                        Icon(Icons.Rounded.Add, "关注作者", tint = PureWhite, modifier = Modifier.size(19.dp).background(Heart, CircleShape))
                    }
                }
            }
            val scale by animateFloatAsState(if (liked) 1.12f else 1f, spring(.42f, 440f), label = "喜欢")
            RailButton(Icons.Rounded.Favorite, if (liked) "取消喜欢" else "喜欢", FormatUtils.likeLabel(entry.favorite, liked),
                if (liked) Heart else PureWhite, scale, onClick = onLike)
            if (post != null) RailButton(ImageVector.vectorResource(R.drawable.ic_comment), "在原帖查看评论",
                entry.commentCount?.let(FormatUtils::fmtCount) ?: "原帖") { openExternalUrl(context, post) }
            else if (clip != null) RailButton(ImageVector.vectorResource(R.drawable.ic_comment), "查询原帖链接",
                if (clip.clipId in vm.discovery.resolvingClipIds) "查询中" else "原帖") { vm.discovery.resolveClipSource(clip, vm::showToast) }
            else if (source != null) RailButton(ImageVector.vectorResource(R.drawable.ic_comment), "查询原帖与评论",
                if (entry.id in vm.resolvingSourceIds) "查询中" else "原帖") { vm.resolveSource(source) }
            RailButton(Icons.Rounded.Star, if (starred) "取消收藏" else "收藏", if (starred) "已收藏" else "收藏",
                if (starred) Gold else PureWhite, onLongClick = { vm.collecting = entry }) { vm.library.toggle(FAVORITES, entry) }
            if (share != null) RailButton(ImageVector.vectorResource(R.drawable.ic_send), "分享视频链接", "分享") {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share)
                runCatching { context.startActivity(Intent.createChooser(intent, "分享视频")) }
                    .onFailure { vm.showToast("未找到可用的分享应用") }
            }
            RecordDisc(entry, playing) { panel(PlayerPanel.QUEUE) }
        }
        key(entry.src) { PortraitSeekBar(player, entry, Modifier.align(Alignment.BottomCenter)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailButton(icon: ImageVector, action: String, label: String, color: Color = PureWhite, scale: Float = 1f,
                       onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().combinedClickable(role = Role.Button, onClickLabel = action, onClick = onClick,
        onLongClick = onLongClick, onLongClickLabel = if (onLongClick == null) null else "收藏到合集"),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(34.dp).graphicsLayer { scaleX = scale; scaleY = scale }, Alignment.Center) {
            Icon(icon, null, tint = Color.Black.copy(.24f), modifier = Modifier.offset(y = 1.dp).size(31.dp))
            Icon(icon, action, tint = color, modifier = Modifier.size(30.dp))
        }
        Text(label, color = PureWhite, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall.copy(shadow = captionShadow, fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun RecordDisc(entry: VideoEntry, playing: Boolean, open: () -> Unit) {
    val spin = remember(entry.likeKey) { Animatable(0f) }
    LaunchedEffect(spin, playing) {
        if (playing) while (true) {
            spin.animateTo(360f, tween(((360f - spin.value) * 30).toInt().coerceAtLeast(1), easing = LinearEasing))
            spin.snapTo(0f)
        }
    }
    Box(Modifier.size(42.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "打开播放列表", onClick = open)
        .graphicsLayer { rotationZ = spin.value }.background(Brush.sweepGradient(listOf(Color.Black, Color.DarkGray,
            Color.Black, Color.DarkGray, Color.Black))).border(1.dp, PureWhite.copy(.18f), CircleShape), Alignment.Center) {
        Box(Modifier.size(34.dp).border(1.dp, PureWhite.copy(.18f), CircleShape))
        if (entry.poster.isNotBlank()) VideoPoster(entry.poster, Modifier.size(26.dp).clip(CircleShape))
        else Icon(Icons.Rounded.MusicNote, "播放列表", tint = PureWhite, modifier = Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PortraitSeekBar(player: Player, entry: VideoEntry, modifier: Modifier) {
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf((entry.durationSec ?: 0) * 1000) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var seekable by remember { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            if (player.currentMediaItem?.mediaId == entry.likeKey) {
                position = player.currentPosition.coerceAtLeast(0)
                if (player.duration > 0) duration = player.duration
                seekable = player.isCurrentMediaItemSeekable
            }
            delay(240)
        }
    }
    val fraction = scrub ?: (position.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (scrub != null) Text("${FormatUtils.fmtDurationMs((duration * fraction).toLong())}  /  ${FormatUtils.fmtDurationMs(duration)}",
            color = PureWhite, modifier = Modifier.background(Color.Black.copy(.75f), CircleShape).padding(horizontal = 14.dp, vertical = 6.dp))
        Slider(fraction, { scrub = it }, enabled = seekable && duration > 0, modifier = Modifier.fillMaxWidth().height(28.dp),
            onValueChangeFinished = { scrub?.let { position = (it * duration).toLong(); player.seekTo(position) }; scrub = null },
            thumb = { Box(Modifier.size(if (scrub == null) 5.dp else 14.dp).background(PureWhite, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(if (scrub == null) 2.dp else 5.dp).background(PureWhite.copy(.3f), CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(PureWhite.copy(.88f), CircleShape))
                }
            })
    }
}
