package com.tw.downloader.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.repository.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.DiscoverySession
import com.tw.downloader.viewmodel.WaterfallViewModel

@Composable
internal fun SourceTabs(session: DiscoverySession) {
    val tabs = rememberLazyListState()
    LaunchedEffect(session.source) {
        val index = session.source.ordinal
        val visible = tabs.layoutInfo.visibleItemsInfo.find { it.index == index }
        if (visible == null || visible.offset < 0 || visible.offset + visible.size > tabs.layoutInfo.viewportEndOffset) {
            tabs.scrollToItem(index)
        }
    }
    LazyRow(Modifier.fillMaxWidth().selectableGroup(), state = tabs,
        contentPadding = PaddingValues(horizontal = pageGutter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(DiscoverySource.entries) { source ->
            FilterChipPill(source.label, source == session.source) { session.select(source) }
        }
    }
}

@Composable
internal fun AlternativeSources(vm: WaterfallViewModel, onDownloads: () -> Unit,
                                play: (List<MediaItem>, Int) -> Unit) {
    val session = vm.discovery
    val context = LocalContext.current
    val source = session.source
    BackHandler { session.select(DiscoverySource.PEKTINO) }
    TabPage {
        PageHeader("发现") {
            if (session.accepted) {
                ToolButton(Icons.Rounded.Download, "下载管理", action = onDownloads)
                ToolButton(Icons.Rounded.Info, "原站条款") { openExternalUrl(context, source.terms) }
                ToolButton(Icons.Rounded.Close, "关闭扩展源并清空本次浏览列表", action = session::close)
            }
        }
        SourceTabs(session)
        if (!session.accepted) {
            EmptyPanel(Icons.Rounded.VerifiedUser, "扩展来源 · 仅限成年人",
                "打开扩展来源须已满 18 岁、达到当地法定成年年龄且当地允许访问。请遵守各站条款，只保存获授权的内容。",
                "我符合条件，继续", session::accept) {
                TextButton(onClick = { openExternalUrl(context, source.terms) }) { Text("查看 ${source.label} 使用条款") }
                TextButton(onClick = session::close) { Text("返回 Pektino") }
            }
        } else when (source) {
            DiscoverySource.TWI_IDOL -> IdolRanking(vm, play)
            DiscoverySource.TWI_CLIP -> ClipRanking(vm)
            DiscoverySource.COS_XIVE -> CosplayLinks()
            DiscoverySource.PEKTINO -> Unit
        }
    }
}

@Composable
private fun CosplayLinks() {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 20.dp)) {
        Text("Cosplay 精选", style = MaterialTheme.typography.titleLarge, color = TextPrimary,
            modifier = Modifier.padding(horizontal = pageGutter))
        Text("在浏览器中打开 CosXive，由你本人在原站完成年龄确认。", color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(pageGutter))
        ActionRow(Icons.Rounded.EmojiEvents, "24 小时排行", detail = "打开原站 ↗") {
            openExternalUrl(context, "https://cosxive.net/ranking/24h")
        }
        ActionRow(Icons.AutoMirrored.Rounded.TrendingUp, "上升趋势", detail = "打开原站 ↗") {
            openExternalUrl(context, "https://cosxive.net/trend")
        }
    }
}

@Composable
private fun ClipRanking(vm: WaterfallViewModel) {
    val session = vm.discovery
    val context = LocalContext.current
    val board = session.clipBoard
    SectionTabs(ClipBoard.entries.map { it.label }, board.ordinal) {
        if (it != board.ordinal) session.showClips(ClipBoard.entries[it])
    }
    Row(Modifier.fillMaxWidth().padding(start = pageGutter, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("TwiClip 聚合榜 · 点击到原站播放", style = MaterialTheme.typography.bodySmall,
            color = TextSecondary, modifier = Modifier.weight(1f))
        ToolButton(Icons.Rounded.Refresh, "刷新榜单", enabled = !session.loading) { session.loadClips(refresh = true) }
        ToolButton(Icons.AutoMirrored.Rounded.OpenInNew, "打开原站榜单") { openExternalUrl(context, board.url) }
    }
    val page = session.clips
    val rows = page?.items.orEmpty().filterNot { vm.relation(it.author) == AuthorRelation.BLOCK }
    var menu by remember(board) { mutableStateOf<RankedClip?>(null) }
    menu?.let { clip ->
        ActionSheet(clip.title.ifBlank { "TwiClip #${clip.rank}" }, { menu = null }) {
            if (clip.tweetUrl.isNotEmpty()) ActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "打开原帖") {
                menu = null; openExternalUrl(context, clip.tweetUrl)
            }
            if (clip.author.isNotEmpty()) {
                val followed = vm.relation(clip.author) == AuthorRelation.FOLLOW
                ActionRow(Icons.Rounded.PersonAdd, if (followed) "取消关注" else "关注 @${clip.author}") {
                    vm.setAuthorRelation(clip.author, if (followed) AuthorRelation.NONE else AuthorRelation.FOLLOW); menu = null
                }
                ActionRow(Icons.Rounded.Block, "屏蔽 @${clip.author}") {
                    vm.setAuthorRelation(clip.author, AuthorRelation.BLOCK); menu = null
                }
            }
            ActionRow(Icons.Rounded.Flag, "举报或申请移除") {
                menu = null; openExternalUrl(context, "https://twiclip.app/content-policy.html")
            }
        }
    }
    when {
        session.loading && rows.isEmpty() -> GridLoading()
        rows.isEmpty() && session.error.isNotBlank() -> EmptyPanel(Icons.Rounded.CloudOff,
            "暂时无法加载", session.error, "重试", { session.loadClips() })
        rows.isEmpty() -> EmptyPanel(Icons.Rounded.SearchOff, "暂无可显示的条目", "可以切换榜单或稍后再试。",
            if (page?.nextOffset != null) "加载下一页" else "刷新", { session.loadClips(refresh = page?.nextOffset == null) })
        else -> key(board) {
            LazyVerticalGrid(videoColumns(), contentPadding = gridPadding, horizontalArrangement = gridGap,
                verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
                items(rows, key = { it.id }) { clip ->
                    ClipCard(clip, { openExternalUrl(context, clip.detailUrl) }, { menu = clip })
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (session.error.isNotBlank()) Text(session.error, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                        when {
                            session.loading -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            page?.nextOffset != null -> TextButton(onClick = { session.loadClips() }) { Text("加载更多") }
                            else -> Text("已显示全部条目", color = TextTertiary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipCard(clip: RankedClip, open: () -> Unit, more: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(posterShape).clickable(onClickLabel = "在 TwiClip 播放", onClick = open)) {
        Box(Modifier.fillMaxWidth().aspectRatio(.82f).clip(posterShape)) {
            VideoPoster(clip.thumbnail, Modifier.matchParentSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color.Transparent, .65f to Color.Transparent, 1f to Color.Black.copy(.8f))))
            Text("#${clip.rank}", color = PureWhite, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(9.dp).background(Color.Black.copy(.62f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 4.dp))
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = PureWhite, modifier = Modifier.size(16.dp))
                Spacer(Modifier.weight(1f))
                Text(FormatUtils.fmtDuration(clip.duration), color = PureWhite, style = MaterialTheme.typography.labelMedium)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                val fallback = if (clip.author.isBlank()) "TwiClip #${clip.rank}" else "@${clip.author}"
                Text(clip.title.ifBlank { fallback }, color = TextPrimary, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val meta = listOfNotNull(clip.views?.let { "${FormatUtils.fmtCount(it)} 播放" },
                    clip.likes?.let { "${if (clip.estimated) "≈" else ""}${FormatUtils.fmtCount(it)} 赞" })
                if (meta.isNotEmpty()) Text(meta.joinToString(" · "), color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ToolButton(Icons.Rounded.MoreHoriz, "更多操作", TextSecondary, action = more)
        }
    }
}
