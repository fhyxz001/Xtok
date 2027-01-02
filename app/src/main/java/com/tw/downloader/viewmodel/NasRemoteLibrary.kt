package com.tw.downloader.viewmodel

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.LIBRARY_PAGE_SIZE
import com.tw.downloader.data.nas.NasApiException
import com.tw.downloader.data.nas.NasMedia
import com.tw.downloader.data.nas.NasMediaItem
import com.tw.downloader.data.nas.nasFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class NasLibrarySort(val code: String, val label: String) {
    NEWEST("added_desc", "最近添加"), OLDEST("added_asc", "最早添加"), NAME("name_asc", "名称"),
    SIZE("size_desc", "文件最大"), DURATION("duration_desc", "时长最长"), RANDOM("random", "随机"),
}

internal class NasLibraryEntry(val item: NasMediaItem, val video: VideoEntry)

/** Every video the NAS has, whoever downloaded it. Kept while the player is open so the list does not jump back. */
internal class NasRemoteLibrary(
    private val scope: CoroutineScope,
    private val client: NasDownloadClient,
    private val media: NasMedia,
    private val toast: (String) -> Unit,
) {
    private var job: Job? = null
    private var version = -1
    private var page = 0
    private var items by mutableStateOf(emptyList<NasMediaItem>())
    val entries by derivedStateOf { items.mapNotNull { item -> client.video(item)?.let { NasLibraryEntry(item, it) } } }
    var total by mutableIntStateOf(0)
        private set
    var hasNext by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var query by mutableStateOf("")
        private set
    var sort by mutableStateOf(NasLibrarySort.NEWEST)
        private set
    var selected by mutableStateOf(emptySet<String>())
        private set
    var deleting by mutableStateOf(false)
        private set

    fun open() {
        if (version != client.connectionVersion) {
            items = emptyList()
            total = 0
            selected = emptySet()
            refresh()
        }
    }

    fun search(text: String) {
        if (text == query) return
        query = text
        load(first = true, wait = 350)
    }

    fun choose(next: NasLibrarySort) {
        if (next == sort && next != NasLibrarySort.RANDOM) return
        sort = next
        items = emptyList()
        load(first = true)
    }

    fun refresh() = load(first = true)
    fun more(manual: Boolean = false) {
        if (!loading && !loadingMore && hasNext && (manual || error.isEmpty())) load(first = false)
    }

    private fun load(first: Boolean, wait: Long = 0) {
        job?.cancel()
        loading = false
        loadingMore = false
        if (!client.has("library")) return
        loading = first
        loadingMore = !first
        error = ""
        job = scope.launch {
            try {
                delay(wait)
                val started = client.connectionVersion
                val nas = client.endpoint()
                val next = if (first) 1 else page + 1
                val result = client.api.library(nas, next, query.trim(), sort.code)
                ensureActive()
                if (started != client.connectionVersion) return@launch
                result.items.forEach { item ->
                    client.links.remember(nas.base, item)
                    if (item.id.isNotEmpty()) media.saved(item.id, item.key)
                }
                // A file that arrives while scrolling shifts the pages; never show the same one twice.
                items = (if (first) result.items else items + result.items).distinctBy { it.key }
                page = next
                total = maxOf(result.total, items.size)
                hasNext = result.hasNext
                version = started
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                error = nasFailure(e)
            } finally {
                if (isActive) { loading = false; loadingMore = false }
            }
        }
    }

    fun toggle(key: String) { selected = if (key in selected) selected - key else selected + key }
    fun selectAll() {
        val all = items.mapTo(linkedSetOf()) { it.key }
        selected = if (selected.containsAll(all)) emptySet() else all
    }
    fun clearSelection() { selected = emptySet() }

    /** Deletes the files themselves. The caller has asked the user to confirm. */
    fun delete(keys: Set<String>) {
        if (deleting || keys.isEmpty()) return
        deleting = true
        scope.launch {
            var failed = 0
            var problem = ""
            try {
                val nas = client.endpoint()
                for (key in keys) {
                    try {
                        client.api.deleteMedia(nas, key)
                    } catch (e: NasApiException) {
                        // Already gone is what the user wanted.
                        if (e.code != 404) { failed++; problem = e.message.orEmpty(); continue }
                    }
                    media.removed(key)
                    items = items.filterNot { it.key == key }
                    total = (total - 1).coerceAtLeast(0)
                    selected = selected - key
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                problem = nasFailure(e)
            } finally {
                deleting = false
                // The NAS list moved up by what was deleted, so the next page starts where this one now ends.
                page = items.size / LIBRARY_PAGE_SIZE
            }
            toast(if (failed == 0) "已从 NAS 删除" else "$failed 个没有删除：$problem")
        }
    }
}