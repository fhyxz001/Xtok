package com.tw.downloader.viewmodel

import androidx.compose.runtime.*
import com.tw.downloader.data.model.FeedRange
import com.tw.downloader.data.model.WaterfallPage
import kotlinx.coroutines.CoroutineScope
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry

/** Keep paging stable when a watch checkpoint hides the current clip or a like changes its score. */
internal class HomeTimeline {
    var generation by mutableIntStateOf(0)
        private set
    private var order = emptyList<String>()
    var currentId: String? = null
    // In-memory only. Two channels may contain the same video at different positions.
    data class Playback(val id: String, val positionMs: Long, val playing: Boolean)
    var playback: Playback? = null

    fun reset() {
        currentId = null
        playback = null
        order = emptyList()
        generation++
    }

    fun resolve(loaded: List<MediaItem>, ranked: List<MediaItem>): List<VideoEntry> {
        val available = loaded.filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }.associateBy { it.id }
        val ids = (order + ranked.map { it.id }).distinct().filter { it in available }
        return ids.map { available.getValue(it).toVideoEntry() }
    }

    fun rememberOrder(videos: List<VideoEntry>) { order = videos.map { it.id } }
}

/** Each home channel owns its cursor, ordered queue and return point, independent of discovery. */
internal class HomeFeed(
    val range: FeedRange,
    scope: CoroutineScope,
    fetch: suspend (FeedQuery, Int) -> WaterfallPage,
    private val pageSize: () -> Int,
    private val enrich: (MediaItem) -> MediaItem,
    private val rank: (List<MediaItem>) -> List<MediaItem>,
    private val hiddenIds: () -> Set<String>,
    onRefreshFailed: (String) -> Unit,
) {
    val timeline = HomeTimeline()
    private val defaults = FeedFilters()
    val pager: FeedPager = FeedPager(scope, fetch, { visibleCount() }, onRefreshFailed,
        stagedRefreshCount = { staged -> defaults.applyTo(staged.map(enrich), "", hiddenIds()).size },
        onRefreshCommitted = timeline::reset)
    val items by derivedStateOf { pager.items.map(enrich) }
    private val candidates by derivedStateOf { defaults.applyTo(items, "", hiddenIds()) }
    private fun visibleCount() = candidates.size
    val ranked by derivedStateOf { if (range == FeedRange.FOR_YOU) rank(candidates) else candidates }

    fun ensureLoaded() {
        if (!pager.initialized) refresh()
    }

    fun refresh() {
        pager.refresh(defaults.query(range, pageSize()))
    }
}
