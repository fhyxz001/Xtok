package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
    private val onRefreshed: () -> Unit = {},
    private val onRefreshFailed: (String) -> Unit = {},
) {
    private var active: Job? = null
    private var query: FeedQuery? = null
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
            items = emptyList()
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

    private fun load(request: FeedQuery, first: Boolean) {
        val requestedPage = if (first) 1 else page + 1
        loading = first
        loadingMore = !first
        loadError = ""
        loadMoreError = ""
        active = scope.launch {
            try {
                val response = fetch(request, requestedPage)
                ensureActive()
                val existing = if (first) emptyList() else items
                val ids = existing.mapTo(mutableSetOf()) { it.id }
                val added = response.items.filter { ids.add(it.id) }
                items = existing + added
                page = requestedPage
                hasNext = response.hasNext
                if (hasNext && added.isEmpty()) loadMoreError = "本页没有新视频，可继续加载"
                if (first) onRefreshed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                if (first) {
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
