package com.tw.downloader.ui.screens

import android.content.Intent
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.viewmodel.DownloadStage
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay

private val captionShadow = Shadow(Color.Black.copy(.7f), blurRadius = 6f)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BoxScope.ShortVideoControls(
    player: Player, entry: VideoEntry, vm: WaterfallViewModel,
    panel: (PlayerPanel) -> Unit, rotate: () -> Unit, onLike: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    fun copyText(value: String) {
        clipboard.setText(AnnotatedString(value))
        if (android.os.Build.VERSION.SDK_INT < 33) vm.showToast("已复制")
    }
    val handle = entry.tweetAccount.trimStart('@')
    val remote = !entry.isLocal && !entry.isNas && entry.provider != com.tw.downloader.data.download.XTOK_NAS_SOURCE
    val liked = vm.likes.isLiked(entry)
    val post = FormatUtils.safeHttpUrl(entry.tweetUrl)
    val share = post ?: entry.src.takeIf {
        remote && (it.startsWith("https://video.twimg.com/") || it.startsWith("https://twiclip.app/media/video/"))
    }
    val clip = if (remote && post == null) vm.discovery.findClip(entry.id, entry.src) else null
    val source = if (remote && post == null && clip == null && entry.urlCd.isNotBlank()) vm.findOnline(entry) else null
    val short = LocalConfiguration.current.screenHeightDp < 680
    val author = when {
        handle.isNotEmpty() -> "@$handle"
        entry.isNas -> "NAS 视频"
        entry.isLocal -> "本地视频"
        else -> "在线视频"
    }
    var expanded by remember(entry.likeKey) { mutableStateOf(false) }
    // Size the scrim with the caption so expanded text is still legible on a white frame.
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Transparent, .36f to PlayerBg.copy(.53f), 1f to PlayerBg.copy(.74f)))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = 14.dp, top = if (expanded) 130.dp else 84.dp, end = 60.dp, bottom = 34.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(author, color = PureWhite, style = MaterialTheme.typography.titleMedium.copy(shadow = captionShadow),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).combinedClickable(
                        onLongClickLabel = "复制作者账号",
                        onLongClick = if (handle.isNotBlank()) ({ copyText(author) }) else null,
                        onClick = {
                            if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) openExternalUrl(context, entry.authorUrl)
                            else panel(PlayerPanel.MORE)
                        }))
                val age = FormatUtils.fmtRelativeTime(entry.postedAt)
                if (age.isNotEmpty()) Text("  ·  $age", color = PureWhite.copy(.82f), style = MaterialTheme.typography.bodySmall)
            }
            val lines = when { !expanded -> 2; short -> 4; else -> 6 }
            if (entry.title.isNotBlank() && entry.title != author) Text(entry.title, color = PureWhite, maxLines = lines,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium.copy(shadow = captionShadow, fontSize = 15.sp, lineHeight = 21.sp),
                modifier = Modifier.combinedClickable(onClick = { expanded = !expanded },
                    onLongClickLabel = "复制视频标题", onLongClick = { copyText(entry.title) }).padding(top = 4.dp))
            CaptionActions(entry, vm, remote, panel, rotate)
        }
        Column(Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(top = 56.dp, end = 1.dp, bottom = 40.dp).width(56.dp)
            .verticalScroll(rememberScrollState(), reverseScrolling = true),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 8.dp else 13.dp)) {
            if (handle.isNotEmpty()) {
                val followed = vm.relation(handle) == AuthorRelation.FOLLOW
                Box(Modifier.size(48.dp, 58.dp), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.size(46.dp).clip(CircleShape).background(PlayerBg)
                        .border(1.5.dp, PureWhite, CircleShape).clickable(onClickLabel = "作者主页") {
                            if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) openExternalUrl(context, entry.authorUrl)
                            else panel(PlayerPanel.MORE)
                        }, Alignment.Center) {
                        Text(handle.take(1).uppercase(), color = PureWhite, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    }
                    if (!followed) Box(Modifier.align(Alignment.BottomCenter).size(32.dp, 24.dp)
                        .clickable(role = Role.Button, onClickLabel = "关注 $handle") { vm.setAuthorRelation(handle, AuthorRelation.FOLLOW) }, Alignment.Center) {
                        Icon(AppIcons.Add, "关注作者", tint = PureWhite, modifier = Modifier.size(21.dp).background(Heart, CircleShape).padding(2.dp))
                    }
                }
            }
            val scale by animateFloatAsState(if (liked) 1.12f else 1f, spring(.42f, 440f), label = "喜欢")
            RailButton(AppIcons.Like, if (liked) "取消喜欢" else "喜欢", FormatUtils.likeLabel(entry.favorite, liked),
                if (liked) Heart else PureWhite, scale, onClick = onLike)
            if (post != null) RailButton(AppIcons.Comment, "在原帖查看评论",
                entry.commentCount?.let(FormatUtils::fmtCount) ?: "原帖") { openExternalUrl(context, post) }
            else if (clip != null) RailButton(AppIcons.Comment, "查询原帖链接",
                if (clip.clipId in vm.discovery.resolvingClipIds) "查询中" else "原帖") { vm.discovery.resolveClipSource(clip, vm::showToast) }
            else if (source != null) RailButton(AppIcons.Comment, "查询原帖与评论",
                if (entry.id in vm.resolvingSourceIds) "查询中" else "原帖") { vm.resolveSource(source) }
            val marks = vm.library.state.marks[entry.likeKey].orEmpty()
            RailButton(AppIcons.Bookmark, "视频书签", if (marks.isEmpty()) "书签" else marks.size.toString(),
                if (marks.isEmpty()) PureWhite else BookmarkGold) { panel(PlayerPanel.MARKS) }
            if (share != null) RailButton(AppIcons.Share, "分享视频链接", "分享", onCopy = { copyText(share) }) {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, share)
                runCatching { context.startActivity(Intent.createChooser(intent, "分享视频")) }
                    .onFailure { vm.showToast("未找到可用的分享应用") }
            }
            SoundDisc(vm.playerPrefs.muted, vm::togglePlayerMuted)
        }
        key(entry.src) {
            PortraitSeekBar(player, entry, Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)))
        }
    }
}

/** Keep audio control on the disc rather than hiding it in the overflow menu. */
@Composable
private fun SoundDisc(muted: Boolean, toggle: () -> Unit) {
    IconButton(onClick = toggle) {
        Box(Modifier.size(44.dp).background(Brush.sweepGradient(listOf(
            Color(0xFF181818), Color(0xFF414141), Color.Black, Color(0xFF393939), Color(0xFF181818),
        )), CircleShape).border(.5.dp, PureWhite.copy(.18f), CircleShape), Alignment.Center) {
            Icon(if (muted) AppIcons.Muted else AppIcons.Sound,
                if (muted) "取消静音" else "静音", tint = PureWhite,
                modifier = Modifier.size(30.dp).background(PlayerBg, CircleShape).padding(5.dp))
        }
    }
}

@Composable
private fun CaptionActions(entry: VideoEntry, vm: WaterfallViewModel, remote: Boolean,
                           panel: (PlayerPanel) -> Unit, rotate: () -> Unit) {
    val caption = MaterialTheme.typography.labelMedium.copy(shadow = captionShadow)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f, fill = false).clip(CircleShape)
            .clickable(role = Role.Button) { panel(PlayerPanel.QUEUE) }
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Playlist, "播放列表", tint = PureWhite, modifier = Modifier.size(18.dp))
            val count = entry.pv?.let { "${FormatUtils.fmtCount(it)} 次播放" }
            Text(count ?: "列表", color = PureWhite, style = caption, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 5.dp))
        }
        if (remote) {
            val nas = vm.prefersNas(entry)
            val state = vm.downloadState(entry.id, entry.urlCd)
            val tint = when {
                nas -> PureWhite
                state.stage == DownloadStage.SAVED -> Cyan
                state.stage == DownloadStage.FAILED -> Heart
                else -> PureWhite
            }
            Row(Modifier.clip(CircleShape).clickable(role = Role.Button) {
                if (nas) vm.downloadOnNas(entry) else vm.downloadToPhone(entry)
            }.heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (nas) Icons.Rounded.CloudDownload else state.stage.icon,
                    if (nas) "下载到 NAS" else state.stage.action, tint = tint, modifier = Modifier.size(20.dp))
                Text(if (nas) "到 NAS" else state.label, color = tint, style = caption,
                    modifier = Modifier.padding(start = 3.dp).widthIn(max = 58.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ToolButton(AppIcons.Fullscreen, "横屏观看", PureWhite, action = rotate)
        ToolButton(AppIcons.More, "更多操作", PureWhite) { panel(PlayerPanel.MORE) }
    }
}

internal val DownloadStage.icon: ImageVector @Composable get() = when (this) {
    DownloadStage.NEW -> AppIcons.Download
    DownloadStage.SAVED -> Icons.Rounded.DownloadDone
    DownloadStage.PAUSED -> AppIcons.Play
    DownloadStage.FAILED -> AppIcons.Refresh
    DownloadStage.WAITING -> Icons.Rounded.HourglassEmpty
    DownloadStage.DOWNLOADING -> AppIcons.Pause
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RailButton(icon: ImageVector, action: String, label: String, color: Color = PureWhite, scale: Float = 1f,
                       onCopy: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 50.dp).combinedClickable(role = Role.Button,
        onClickLabel = action, onClick = onClick, onLongClick = onCopy, onLongClickLabel = if (onCopy == null) null else "复制链接"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(36.dp).graphicsLayer { scaleX = scale; scaleY = scale }, Alignment.Center) {
            Icon(icon, null, tint = Color.Black.copy(.24f), modifier = Modifier.offset(y = 1.dp).size(37.dp))
            Icon(icon, action, tint = color, modifier = Modifier.size(36.dp))
        }
        Text(label, color = PureWhite, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium.copy(shadow = captionShadow, fontWeight = FontWeight.SemiBold))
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
        Slider(fraction, { scrub = it }, enabled = seekable && duration > 0, modifier = Modifier.fillMaxWidth().height(32.dp),
            onValueChangeFinished = { scrub?.let { position = (it * duration).toLong(); player.seekTo(position) }; scrub = null },
            thumb = { Box(Modifier.size(if (scrub == null) 5.dp else 14.dp).background(PureWhite, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(if (scrub == null) 2.dp else 5.dp).background(PureWhite.copy(.3f), CircleShape)) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(PureWhite.copy(.88f), CircleShape))
                }
            })
    }
}
