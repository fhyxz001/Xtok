package com.tw.downloader.ui.screens

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.player.SeekBarState
import com.tw.downloader.viewmodel.DownloadStage
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.delay

private val captionShadow = Shadow(Color.Black.copy(.7f), blurRadius = 6f)

/** The line sits close to the bottom edge, most of the touch area is above it. */
private val portraitLine = 9.dp

/** Above the system's own swipe area too, where a drag would switch apps instead of seeking. */
private val bottomInsets: WindowInsets
    @Composable get() = WindowInsets.safeDrawing.union(WindowInsets.mandatorySystemGestures)
        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

/**
 * Author, caption and actions of one page. They belong to the page and travel with it, which also lets a
 * swipe that starts on a button or on the caption turn the page.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShortVideoControls(
    entry: VideoEntry, vm: WaterfallViewModel, playing: Boolean, opacity: () -> Float,
    panel: (PlayerPanel) -> Unit, onLike: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboardManager.current
    fun copyText(value: String) {
        view.haptic(Haptic.LONG)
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
    var overflows by remember(entry.likeKey) { mutableStateOf(false) }
    val captionTop by animateDpAsState(if (expanded) 150.dp else 90.dp, spring(stiffness = Spring.StiffnessMediumLow), label = "文案遮罩")
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = opacity() }) {
        // Size the scrim with the caption so expanded text is still legible on a white frame.
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Transparent, .36f to PlayerBg.copy(.5f), 1f to PlayerBg.copy(.72f)))
            .windowInsetsPadding(bottomInsets)
            .padding(start = 14.dp, top = captionTop, end = 76.dp, bottom = seekBarTouch)) {
            Row(Modifier.heightIn(min = 44.dp).combinedClickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClickLabel = "作者主页", onLongClickLabel = "复制作者账号",
                onLongClick = if (handle.isNotBlank()) ({ copyText(author) }) else null,
                onClick = {
                    if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) openExternalUrl(context, entry.authorUrl)
                    else panel(PlayerPanel.MORE)
                }), verticalAlignment = Alignment.CenterVertically) {
                Text(author, color = PureWhite, style = MaterialTheme.typography.titleMedium.copy(shadow = captionShadow),
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                val age = FormatUtils.fmtRelativeTime(entry.postedAt)
                if (age.isNotEmpty()) Text("  ·  $age", color = PureWhite.copy(.82f), maxLines = 1,
                    style = MaterialTheme.typography.bodySmall.copy(shadow = captionShadow))
            }
            if (entry.title.isNotBlank() && entry.title != author) {
                val lines = when { !expanded -> 2; short -> 5; else -> 10 }
                // Collapsing first measures the long text with two lines, only then is the label needed again.
                Column(Modifier.fillMaxWidth().combinedClickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClickLabel = if (expanded) "收起标题" else "展开标题",
                    onLongClickLabel = "复制视频标题", onLongClick = { copyText(entry.title) },
                    onClick = { if (overflows || expanded) expanded = !expanded })) {
                    Text(entry.title, color = PureWhite, maxLines = lines, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
                        style = MaterialTheme.typography.bodyMedium.copy(shadow = captionShadow, fontSize = 15.sp, lineHeight = 21.sp),
                        modifier = Modifier.fillMaxWidth().animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)))
                    if (overflows || expanded) Text(if (expanded) "收起" else "展开", color = PureWhite,
                        style = MaterialTheme.typography.labelLarge.copy(shadow = captionShadow),
                        modifier = Modifier.padding(top = 3.dp, bottom = 5.dp))
                    else Spacer(Modifier.height(4.dp))
                }
            }
            CaptionActions(entry, vm, remote)
        }
        val railScroll = rememberScrollState()
        // Leave vertical swipes to the page unless a very short screen really has to scroll the rail.
        val railScrolls by remember { derivedStateOf { railScroll.maxValue in 1 until Int.MAX_VALUE } }
        Column(Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing.union(bottomInsets))
            .padding(top = 56.dp, end = 4.dp, bottom = seekBarTouch).width(60.dp)
            .verticalScroll(railScroll, enabled = railScrolls, reverseScrolling = true),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (short) 7.dp else 12.dp)) {
            if (handle.isNotEmpty()) Avatar(handle, entry.likeKey, vm.relation(handle) == AuthorRelation.FOLLOW,
                onOpen = {
                    if (FormatUtils.safeHttpUrl(entry.authorUrl) != null) openExternalUrl(context, entry.authorUrl)
                    else panel(PlayerPanel.MORE)
                }, onFollow = {
                    view.haptic(Haptic.CONFIRM)
                    vm.setAuthorRelation(handle, AuthorRelation.FOLLOW)
                })
            val pop = rememberLikePop(entry.likeKey, liked)
            val likeTint by animateColorAsState(if (liked) Heart else PureWhite, tween(140), label = "喜欢")
            RailButton(AppIcons.Like, if (liked) "取消喜欢" else "喜欢", FormatUtils.likeLabel(entry.favorite, liked),
                likeTint, pop = pop, onClick = { view.haptic(if (liked) Haptic.TAP else Haptic.CONFIRM); onLike() })
            if (post != null) RailButton(AppIcons.Comment, "在原帖查看评论",
                entry.commentCount?.let { "${FormatUtils.fmtCount(it)} 原帖" } ?: "原帖") { openExternalUrl(context, post) }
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
            RailButton(AppIcons.More, "更多操作", "更多") { panel(PlayerPanel.MORE) }
            SoundDisc(entry, vm.playerPrefs.muted, playing) { view.haptic(Haptic.TAP); vm.togglePlayerMuted() }
        }
    }
}

/** The bar of the page on screen. Neighbours show the same hairline at rest, so nothing jumps when a page settles. */
@Composable
internal fun BoxScope.PortraitProgress(state: SeekBarState?, paused: Boolean, loading: Boolean,
                                       onSeek: (Long) -> Unit, onRefused: () -> Unit) {
    if (state == null) {
        Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(bottomInsets)
            .padding(start = 12.dp, end = 12.dp, bottom = portraitLine - 1.dp).fillMaxWidth().height(2.dp)
            .background(PureWhite.copy(.22f), CircleShape))
        return
    }
    AnimatedVisibility(state.scrubbing, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(140)), exit = fadeOut(tween(200))) {
        Box(Modifier.fillMaxWidth().height(300.dp).background(Brush.verticalGradient(
            0f to Color.Transparent, .6f to PlayerBg.copy(.5f), 1f to PlayerBg.copy(.78f))))
    }
    ScrubTime(state, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(bottomInsets).padding(bottom = 76.dp))
    SeekBar(state, paused, loading, onSeek, onRefused,
        Modifier.align(Alignment.BottomCenter).windowInsetsPadding(bottomInsets), lineBottom = portraitLine)
}

@Composable
private fun Avatar(handle: String, key: Any, followed: Boolean, onOpen: () -> Unit, onFollow: () -> Unit) {
    Box(Modifier.size(52.dp, 62.dp), contentAlignment = Alignment.TopCenter) {
        val touch = remember { MutableInteractionSource() }
        val press by touch.pressScale()
        Box(Modifier.size(50.dp).graphicsLayer { scaleX = press; scaleY = press }.clip(CircleShape)
            .clickable(touch, null, onClickLabel = "作者主页", role = Role.Button, onClick = onOpen), contentAlignment = Alignment.Center) {
            Box(Modifier.size(48.dp).clip(CircleShape).background(PlayerBg).border(1.5.dp, PureWhite, CircleShape), Alignment.Center) {
                Text(handle.take(1).uppercase(), color = PureWhite, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
        }
        // Keep the badge long enough to show the tick, then let it shrink away.
        var settled by remember(key) { mutableStateOf(followed) }
        LaunchedEffect(key, followed) {
            if (followed && !settled) delay(800)
            settled = followed
        }
        AnimatedVisibility(!settled, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(120)),
            exit = scaleOut(tween(220, easing = AppEaseOut), targetScale = .2f) + fadeOut(tween(200))) {
            val turn by animateFloatAsState(if (followed) 0f else -90f, spring(dampingRatio = .6f, stiffness = 420f), label = "关注")
            val fill by animateColorAsState(if (followed) PureWhite else Heart, tween(180), label = "关注底色")
            Box(Modifier.size(44.dp).clickable(remember { MutableInteractionSource() }, null, enabled = !followed,
                onClickLabel = "关注 $handle", role = Role.Button, onClick = onFollow), Alignment.BottomCenter) {
                Box(Modifier.size(24.dp).background(fill, CircleShape), Alignment.Center) {
                    Crossfade(followed, animationSpec = tween(160), label = "关注图标") { done ->
                        Icon(if (done) Icons.Rounded.Check else AppIcons.Add, if (done) "已关注" else "关注作者",
                            tint = if (done) Heart else PureWhite,
                            modifier = Modifier.size(16.dp).graphicsLayer { if (done) rotationZ = turn })
                    }
                }
            }
        }
    }
}

/** A record that spins while sound is playing. Tapping it mutes the player. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SoundDisc(entry: VideoEntry, muted: Boolean, playing: Boolean, onClick: () -> Unit) {
    val turn = remember { Animatable(0f) }
    val spinning = playing && !muted
    LaunchedEffect(spinning) {
        while (spinning && motionEnabled()) {
            turn.animateTo(turn.value + 360f, tween(9_000, easing = LinearEasing))
            turn.snapTo(turn.value % 360f)
        }
    }
    val touch = remember { MutableInteractionSource() }
    val press by touch.pressScale()
    Column(Modifier.fillMaxWidth().heightIn(min = 50.dp).combinedClickable(touch, null, role = Role.Button,
        onClickLabel = if (muted) "取消静音" else "静音", onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(42.dp).graphicsLayer { scaleX = press; scaleY = press }, Alignment.Center) {
            Box(Modifier.matchParentSize().graphicsLayer { rotationZ = turn.value }.background(
                Brush.sweepGradient(listOf(Color(0xFF2C2C33), Color(0xFF0E0E11), Color(0xFF2C2C33), Color(0xFF0E0E11), Color(0xFF2C2C33))),
                CircleShape), Alignment.Center) {
                VideoPoster(entry.poster, Modifier.size(24.dp).clip(CircleShape))
            }
            Box(Modifier.size(24.dp).background(Color.Black.copy(if (muted) .6f else .34f), CircleShape), Alignment.Center) {
                Icon(if (muted) AppIcons.Muted else AppIcons.Sound, if (muted) "取消静音" else "静音",
                    tint = PureWhite, modifier = Modifier.size(15.dp))
            }
        }
        Text(if (muted) "已静音" else "声音", color = PureWhite, maxLines = 1,
            style = MaterialTheme.typography.labelMedium.copy(shadow = captionShadow, fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun CaptionActions(entry: VideoEntry, vm: WaterfallViewModel, remote: Boolean) {
    if (!remote) return
    val view = LocalView.current
    val nas = vm.prefersNas(entry)
    val state = vm.downloadState(entry.id, entry.urlCd)
    val tint = when {
        nas -> PureWhite
        state.stage == DownloadStage.SAVED -> Cyan
        state.stage == DownloadStage.FAILED -> Heart
        else -> PureWhite
    }
    val percent = if (!nas && state.stage == DownloadStage.DOWNLOADING) vm.downloadProgress(entry.id)?.percent ?: 0 else 0
    val filled by animateFloatAsState(percent.coerceIn(0, 100) / 100f, tween(300), label = "下载进度")
    val touch = remember { MutableInteractionSource() }
    val press by touch.pressScale()
    Box(Modifier.clickable(touch, null, role = Role.Button) {
            view.haptic(Haptic.TAP)
            if (nas) vm.downloadOnNas(entry) else vm.downloadToPhone(entry)
        }.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
        Row(Modifier.graphicsLayer { scaleX = press; scaleY = press }.clip(CircleShape).background(PureWhite.copy(.16f))
            .drawBehind { if (filled > 0f) drawRect(Cyan.copy(.34f), size = Size(size.width * filled, size.height)) }
            .heightIn(min = 34.dp).padding(horizontal = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (nas) Icons.Rounded.CloudDownload else state.stage.icon,
                if (nas) "下载到 NAS" else state.stage.action, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(when {
                nas -> vm.nasLabel(entry)
                state.stage == DownloadStage.NEW && vm.nasMedia.has(entry.id) -> "NAS 已有 · 到手机"
                else -> state.label
            }, color = tint,
                style = MaterialTheme.typography.labelLarge.copy(shadow = captionShadow),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp))
        }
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
private fun RailButton(icon: ImageVector, action: String, label: String, color: Color = PureWhite, pop: LikePop? = null,
                       onCopy: (() -> Unit)? = null, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val press by touch.pressScale()
    Column(Modifier.fillMaxWidth().heightIn(min = 50.dp).combinedClickable(touch, null, role = Role.Button,
        onClickLabel = action, onClick = onClick, onLongClick = onCopy, onLongClickLabel = if (onCopy == null) null else "复制链接"),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box((if (pop == null) Modifier else Modifier.likeRing(pop, Heart)).size(38.dp).graphicsLayer {
            val scale = press * (pop?.scale?.value ?: 1f)
            scaleX = scale
            scaleY = scale
        }, Alignment.Center) {
            Icon(icon, null, tint = Color.Black.copy(.24f), modifier = Modifier.offset(y = 1.dp).size(37.dp))
            Icon(icon, action, tint = color, modifier = Modifier.size(36.dp))
        }
        Text(label, color = PureWhite, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium.copy(shadow = captionShadow, fontWeight = FontWeight.SemiBold))
    }
}
