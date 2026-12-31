package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.tw.downloader.data.model.FeedRange
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.SourceLinks
import com.tw.downloader.data.model.WaterfallPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class FeedQuery(val range: FeedRange, val category: String, val sort: String, val perPage: Int)

/** A cursor belongs to one server query. Local filters must not change what the next page requests. */
internal class FeedPager(
    private val scope: CoroutineScope,
    private val fetch: suspend (FeedQuery, Int) -> WaterfallPage,
    private val visibleCount: (() -> Int)? = null,
    private val onRefreshFailed: (String) -> Unit = {},
    private val stagedRefreshCount: ((List<MediaItem>) -> Int)? = null,
    private val onRefreshCommitted: () -> Unit = {},
) {
    private var active: Job? = null
    private var query: FeedQuery? = null
    val initialized get() = query != null
    private var page = 0
    var items by mutableStateOf(emptyList<MediaItem>())
        private set
    var loading by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var hasNext by mutableStateOf(false)
        private set
    var loadError by mutableStateOf("")
        private set
    var loadMoreError by mutableStateOf("")
        private set

    fun refresh(next: FeedQuery) {
        active?.cancel()
        if (next != query) {
            if (stagedRefreshCount == null || query?.range != next.range) items = emptyList()
            page = 0
            hasNext = false
        }
        query = next
        load(next, first = true)
    }

    fun more(manual: Boolean = false) {
        if (loading || loadingMore || !hasNext || (!manual && loadMoreError.isNotEmpty())) return
        load(query ?: return, first = false)
    }

    fun refill(filtersChanged: Boolean = false) {
        val request = query ?: return
        if (visibleCount == null || loading || loadingMore || !hasNext || loadError.isNotEmpty()) return
        if (!filtersChanged && loadMoreError.isNotEmpty()) return
        if (visibleCount() < minOf(20, request.perPage)) load(request, first = false, topUp = true)
    }

    private fun load(request: FeedQuery, first: Boolean, topUp: Boolean = first) {
        loading = first
        loadingMore = !first
        loadError = ""
        loadMoreError = ""
        active = scope.launch {
            var replacing = first
            try {
                // Home swaps the whole new batch only once it is ready (including the filter top-up).
                val stagedCount = if (first) stagedRefreshCount else null
                var staged = emptyList<MediaItem>()
                var cursor = if (first) 0 else page
                var nextAvailable = false
                val count = visibleCount
                val target = minOf(20, request.perPage) + if (topUp) 0 else count?.invoke() ?: 0
                val ids = mutableSetOf<String>()
                fun register(item: MediaItem): Boolean {
                    val duplicate = item.id in ids || item.urlCd in ids
                    ids.add(item.id)
                    if (item.urlCd.isNotBlank()) ids.add(item.urlCd)
                    return !duplicate
                }
                if (!first) items.forEach { register(it) }
                var remaining = 4
                do {
                    val requestedPage = cursor + 1
                    val response = fetch(request, requestedPage)
                    ensureActive()
                    val added = response.items.filter(::register)
                    cursor = requestedPage
                    nextAvailable = response.hasNext
                    if (stagedCount != null) {
                        staged = staged + added
                    } else {
                        items = if (replacing) added else items + added
                        replacing = false
                        page = cursor
                        hasNext = nextAvailable
                    }
                    remaining--
                    if (!nextAvailable) break
                    if (count == null) {
                        if (added.isEmpty()) loadMoreError = "本页没有新视频，可继续加载"
                        break
                    }
                    if ((stagedCount?.invoke(staged) ?: count()) >= target) break
                    if (remaining == 0) loadMoreError = "已连续筛选 4 页"
                } while (remaining > 0)
                if (stagedCount != null) Snapshot.withMutableSnapshot {
                    onRefreshCommitted()
                    items = staged
                    page = cursor
                    hasNext = nextAvailable
                    loading = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                if (replacing) {
                    loadError = error.message ?: "加载失败"
                    if (items.isNotEmpty()) onRefreshFailed(loadError)
                } else {
                    loadMoreError = error.message ?: "加载更多失败"
                }
            } finally {
                if (isActive) {
                    loading = false
                    loadingMore = false
                }
            }
        }
    }

    fun updateSource(item: MediaItem, links: SourceLinks) {
        items = items.map {
            if (it.id != item.id || it.urlCd != item.urlCd) it else it.copy(
                tweetUrl = links.tweetUrl.ifEmpty { it.tweetUrl },
                tweetAccount = links.tweetAccount.ifEmpty { it.tweetAccount },
                authorUrl = links.authorUrl.ifEmpty { it.authorUrl },
            )
        }
    }
}
