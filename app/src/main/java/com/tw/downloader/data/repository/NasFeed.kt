package com.tw.downloader.data.repository

import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.model.FeedRange
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.PEKTINO
import com.tw.downloader.data.model.TWI_IDOL
import com.tw.downloader.data.model.TWI_CLIP
import com.tw.downloader.data.model.SFM_COMPILE
import com.tw.downloader.data.model.WaterfallPage
import com.tw.downloader.data.model.sourceAccepts
import com.tw.downloader.data.model.videoIdPattern
import com.tw.downloader.data.nas.NasFeedPage
import com.tw.downloader.data.nas.NasFeedVideo
import com.tw.downloader.data.nas.NasMedia
import com.tw.downloader.data.nas.NasSourceInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException

// Board names on the NAS, see XTOK_API.md section 5. Null: the NAS has no equivalent, so load it directly.
internal val IdolBoard.nasRange: String get() = when (this) {
    IdolBoard.DAY -> "daily"
    IdolBoard.WEEK -> "weekly"
    IdolBoard.MONTH -> "monthly"
    IdolBoard.YEAR -> "yearly"
    IdolBoard.WEEK_LIKES -> "weekly_likes"
    IdolBoard.MONTH_LIKES -> "monthly_likes"
    IdolBoard.YEAR_LIKES -> "yearly_likes"
    IdolBoard.LATEST -> "newest"
    IdolBoard.RANDOM -> "random"
}

internal val ClipBoard.nasRange: String get() = when (this) {
    ClipBoard.HEAT -> "trending"
    ClipBoard.DAY -> "daily"
    ClipBoard.WEEK -> "weekly"
    ClipBoard.MONTH -> "monthly"
    ClipBoard.NEWEST -> "newest"
    ClipBoard.ALL -> "all"
}

internal val ClipSort.nasSort: String get() = when (this) {
    ClipSort.RANK -> "default"
    ClipSort.LIKES -> "favorite"
    ClipSort.VIEWS -> "pv"
    ClipSort.DURATION -> "duration_desc"
    ClipSort.RECENT -> "newest"
}

/** Cursors from the NAS are page numbers and must never be sent to the source itself. */
private const val NAS_CURSOR = "nas:"

internal fun NasFeedVideo.toMediaItem(): MediaItem? {
    if (!videoIdPattern.matches(id) || !sourceAccepts(source, url)) return null
    val handle = author.trim().trimStart('@')
    return MediaItem(
        id = id, url = url, thumbnail = thumbnail.takeIf { it.startsWith("https://") }.orEmpty(),
        title = title.ifBlank { if (handle.isEmpty()) id else "@$handle" }, duration = duration?.takeIf { it > 0 },
        favorite = favoriteCount, pv = playCount, commentCount = commentCount, postedAt = postedAt,
        tweetUrl = sourceUrl.takeIf { it.startsWith("https://") }.orEmpty(), tweetAccount = handle,
        authorUrl = authorUrl.takeIf { it.startsWith("https://") }.orEmpty(), urlCd = urlCd, provider = source,
    )
}

/**
 * Loads feeds through the NAS for a phone that cannot reach the sources itself.
 * Every method returns null when the NAS cannot help, and the caller then loads the source directly.
 */
internal class NasFeed(private val client: NasDownloadClient, private val media: NasMedia) {
    private var known: List<NasSourceInfo> = emptyList()
    private var version = -1
    /** First pages already asked for. Asking again is a pull to refresh, which must get past the NAS cache. */
    private val opened = HashSet<String>()

    private suspend fun load(source: String, range: String, page: Int, size: Int, sort: String = "", category: String = "",
                             seed: String = ""): NasFeedPage? {
        if (!media.relaying() || !client.has("feed")) return null
        return try {
            val nas = client.endpoint()
            if (version != client.connectionVersion || known.isEmpty()) {
                known = client.api.sources(nas)
                version = client.connectionVersion
                opened.clear()
            }
            val info = known.firstOrNull { it.id == source } ?: return null
            if (info.ranges.none { it.id == range }) return null
            if (sort.isNotEmpty() && sort != "default" && info.sorts.none { it.id == sort }) return null
            // The other sources pause for 15 minutes when asked too often, so their cached page is good enough.
            val again = source == PEKTINO && page == 1 && !opened.add("$range:$sort:$category:$size")
            val query = mapOf("source" to source, "range" to range, "sort" to sort, "category" to category,
                "page" to "$page", "per_page" to "$size", "seed" to seed, "refresh" to if (again) "true" else "")
                .filterValues { it.isNotEmpty() }
            client.api.feed(nas, query).also { result ->
                for (item in result.items) {
                    client.links.rememberRelay(nas.base, item.url, item.relayUrl)
                    if (item.thumbnail.isNotEmpty()) client.links.rememberRelay(nas.base, item.thumbnail, item.relayThumbnail)
                    if (item.mediaKey != null) media.saved(item.id, item.mediaKey)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            media.report(e)
            null
        }
    }

    suspend fun waterfall(range: FeedRange, page: Int, perPage: Int, category: String, sort: String): WaterfallPage? {
        if (range == FeedRange.FOR_YOU) return coroutineScope {
            // The same mix as the direct feed, so the recommendation model sees comparable candidates.
            val pages = listOf(FeedRange.DAILY, FeedRange.WEEKLY, FeedRange.RANDOM)
                .map { async { waterfall(it, page, perPage, "", "") } }.awaitAll().filterNotNull()
            if (pages.isEmpty()) null
            else WaterfallPage(pages.flatMap { it.items }.distinctBy { it.id }, page, perPage, pages.any { it.hasNext })
        }
        val result = load(PEKTINO, range.code, page, perPage, sort, category) ?: return null
        return WaterfallPage(result.items.mapNotNull { it.toMediaItem() }.distinctBy { it.id }, page, perPage, result.hasNext)
    }

    suspend fun idols(board: IdolBoard, limit: Int, cursor: String?, seed: String?): IdolPage? {
        val page = when {
            cursor == null -> 1
            cursor.startsWith(NAS_CURSOR) -> cursor.removePrefix(NAS_CURSOR).toIntOrNull() ?: return null
            else -> return null
        }
        val result = load(TWI_IDOL, board.nasRange, page, limit, seed = if (board.isRandom) seed.orEmpty() else "")
        if (result == null) {
            if (page > 1) throw IOException("TwiIdol 的连接方式已变化，请刷新列表")
            return null
        }
        return IdolPage(result.items.mapNotNull { it.toMediaItem() }.distinctBy { it.id },
            if (result.hasNext && !board.isRandom) "$NAS_CURSOR${page + 1}" else null)
    }

    suspend fun clips(board: ClipBoard, offset: Int, sort: ClipSort): ClipPage? {
        // The direct API counts raw rows, so an offset in the middle of a page belongs to a direct listing.
        if (offset % board.pageSize != 0) return null
        val page = offset / board.pageSize + 1
        val result = load(TWI_CLIP, board.nasRange, page, board.pageSize, board.effectiveSort(sort).nasSort) ?: return null
        val clips = result.items.mapIndexedNotNull { index, item ->
            val video = item.toMediaItem() ?: return@mapIndexedNotNull null
            val clip = item.url.substringAfterLast('/')
            RankedClip(
                id = video.id, clipId = clip, rank = offset + index + 1, title = item.title, author = video.tweetAccount,
                authorUrl = video.authorUrl, thumbnail = video.thumbnail, videoUrl = video.url,
                detailUrl = "${board.url}${if ('?' in board.url) "&" else "?"}clip=$clip&position=${offset + index + 1}",
                tweetUrl = video.tweetUrl, urlCd = video.urlCd, duration = video.duration, views = video.pv,
                likes = video.favorite, estimated = item.likesEstimated,
            )
        }.distinctBy { it.id }
        return ClipPage(clips, (offset + board.pageSize).takeIf { result.hasNext && clips.isNotEmpty() })
    }

    suspend fun sfmCompile(page: Int): SfmCompilePage? {
        val result = load(SFM_COMPILE, "newest", page, 30) ?: return null
        return SfmCompilePage(result.items.mapNotNull { it.toMediaItem() }.distinctBy { it.id }, if (result.hasNext) page + 1 else null)
    }
}
