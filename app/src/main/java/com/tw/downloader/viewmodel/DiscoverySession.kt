package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.SourceLinks
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/** Only the selected source and board names are persisted; pages and cursors stay in memory. */
internal class DiscoverySession(
    private val scope: CoroutineScope,
    private val fetchClips: suspend (ClipBoard, Int, ClipSort) -> ClipPage,
    private val fetchIdols: suspend (IdolBoard, Int, String?, String?) -> IdolPage,
    private val resolveClipTweet: suspend (String) -> SourceLinks = { SourceLinks() },
    private val fetchSfmCompile: suspend (SfmCompileBoard, Int) -> SfmCompilePage = { _, _ -> SfmCompilePage(emptyList(), null) },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Cached<T>(val data: T, val created: Long)
    private fun <T> Cached<T>?.fresh() = this?.takeIf { now() - it.created < 15 * 60_000 }?.data

    private val clipCache = mutableMapOf<Pair<ClipBoard, ClipSort>, Cached<ClipPage>>()
    private val idolCache = mutableMapOf<IdolBoard, Cached<IdolPage>>()
    private val sfmCache = mutableMapOf<SfmCompileBoard, Cached<SfmCompilePage>>()
    private var clipJob: Job? = null
    private var idolJob: Job? = null
    private var sfmJob: Job? = null
    private val resolveJobs = mutableListOf<Job>()
    private var randomSeed = "1"

    var source by mutableStateOf(DiscoverySource.PEKTINO)
        private set
    var accepted by mutableStateOf(true)
        private set

    // TwiClip state
    var clipBoard by mutableStateOf(ClipBoard.DAY)
        private set
    var clipSort by mutableStateOf(ClipSort.RANK)
        private set
    var clips by mutableStateOf<ClipPage?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var resolvingClipIds by mutableStateOf(emptySet<String>())
        private set

    // TwiIdol state
    var idolBoard by mutableStateOf(IdolBoard.WEEK)
        private set
    var idols by mutableStateOf(emptyList<MediaItem>())
        private set
    var idolNextCursor by mutableStateOf<String?>(null)
        private set
    var idolLoading by mutableStateOf(false)
        private set
    var idolError by mutableStateOf("")
        private set

    // SFMCompile state
    var sfmBoard by mutableStateOf(SfmCompileBoard.LATEST)
        private set
    var sfmItems by mutableStateOf(emptyList<MediaItem>())
        private set
    var sfmNextPage by mutableStateOf<Int?>(null)
        private set
    var sfmLoading by mutableStateOf(false)
        private set
    var sfmError by mutableStateOf("")
        private set

    var unavailable by mutableStateOf(emptySet<String>())
        private set

    val selection get() = DiscoverySelection(source, idolBoard, clipBoard, clipSort, sfmBoard)

    fun restore(selection: DiscoverySelection) {
        idolBoard = selection.idol
        clipBoard = selection.clips
        clipSort = clipBoard.effectiveSort(selection.sort)
        sfmBoard = selection.sfm
        select(selection.source)
    }

    fun select(next: DiscoverySource) {
        if (source == next) return
        clipJob?.cancel()
        idolJob?.cancel()
        sfmJob?.cancel()
        loading = false
        idolLoading = false
        sfmLoading = false
        source = next
        if (accepted) loadCurrent()
    }

    fun accept() {
        accepted = true
        loadCurrent()
    }

    private fun loadCurrent() {
        when (source) {
            DiscoverySource.TWI_CLIP -> showClips(clipBoard, clipSort)
            DiscoverySource.TWI_IDOL -> showIdols(idolBoard)
            DiscoverySource.SFM_COMPILE -> showSfm(sfmBoard)
            DiscoverySource.PEKTINO -> Unit
        }
    }

    fun close() {
        select(DiscoverySource.PEKTINO)
        // A lookup that outlives the session would still contact the site and report on a list that is gone.
        resolveJobs.forEach { it.cancel() }
        resolveJobs.clear()
        clipCache.clear()
        idolCache.clear()
        sfmCache.clear()
        clips = null
        idols = emptyList()
        idolNextCursor = null
        sfmItems = emptyList()
        sfmNextPage = null
        error = ""
        idolError = ""
        sfmError = ""
        unavailable = emptySet()
        resolvingClipIds = emptySet()
    }

    // ── TwiIdol ──

    fun showIdols(board: IdolBoard) {
        idolJob?.cancel()
        idolLoading = false
        idolError = ""
        idolBoard = board
        val cached = if (board.isRandom) null else idolCache[board].fresh()
        idols = cached?.items.orEmpty()
        idolNextCursor = cached?.nextCursor
        if (cached == null) loadIdols(refresh = true)
    }

    fun loadIdols(refresh: Boolean = false) {
        if (idolLoading || !accepted || source != DiscoverySource.TWI_IDOL) return
        val board = idolBoard
        val resetting = refresh || board.isRandom || idols.isEmpty()
        val cursor = if (resetting) null else idolNextCursor ?: return
        if (board.isRandom && resetting) {
            randomSeed = System.currentTimeMillis().toString()
        }
        val seed = if (board.isRandom) randomSeed else null
        idolLoading = true
        idolError = ""
        idolJob = scope.launch {
            try {
                val result = fetchIdols(board, 30, cursor, seed)
                ensureActive()
                val prior = if (resetting) emptyList() else idols
                val combined = (prior + result.items).distinctBy { it.id }
                val next = result.nextCursor?.takeIf { combined.size > prior.size }
                idols = combined
                idolNextCursor = next
                if (!board.isRandom) {
                    val created = if (resetting) now() else idolCache[board]?.created ?: now()
                    idolCache[board] = Cached(IdolPage(combined, next), created)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                idolError = (e as? IOException)?.message?.takeIf { it.startsWith("TwiIdol") }
                    ?: "TwiIdol 加载失败，请检查网络/代理或稍后重试"
            } finally {
                if (isActive) idolLoading = false
            }
        }
    }

    // ── TwiClip ──

    fun showClips(board: ClipBoard, sort: ClipSort = clipSort) {
        clipJob?.cancel()
        loading = false
        error = ""
        clipBoard = board
        clipSort = board.effectiveSort(sort)
        val key = board to clipSort
        clips = clipCache[key].fresh()
        if (clips == null) loadClips()
    }

    fun changeClipSort(sort: ClipSort) {
        if (!clipBoard.supportsSort || sort == clipSort) return
        showClips(clipBoard, sort)
    }

    fun loadClips(refresh: Boolean = false) {
        if (loading || !accepted || source != DiscoverySource.TWI_CLIP) return
        val board = clipBoard
        val sort = board.effectiveSort(clipSort)
        val key = board to sort
        val previous = if (refresh) null else clips
        val offset = if (previous == null) 0 else previous.nextOffset ?: return
        loading = true
        error = ""
        clipJob = scope.launch {
            try {
                val result = fetchClips(board, offset, sort)
                ensureActive()
                val prior = previous?.items.orEmpty()
                val combined = (prior + result.items).distinctBy { it.id }
                val page = ClipPage(combined, result.nextOffset?.takeIf { it > offset && combined.size > prior.size })
                clips = page
                val created = if (previous == null) now() else clipCache[key]?.created ?: now()
                clipCache[key] = Cached(page, created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                error = (e as? IOException)?.message?.takeIf { it.startsWith("TwiClip") }
                    ?: "TwiClip 加载失败，请检查网络/代理或稍后重试"
            } finally {
                if (isActive) loading = false
            }
        }
    }

    fun findClip(id: String, url: String): RankedClip? =
        clips?.items?.find { it.id == id && it.videoUrl == url }

    fun findMediaItem(id: String, url: String): MediaItem? =
        idols.find { it.id == id && it.url == url }
            ?: sfmItems.find { it.id == id && it.url == url }
            ?: clips?.items?.find { it.id == id && it.videoUrl == url }?.toMediaItem()

    // ── SFMCompile ──

    fun showSfm(board: SfmCompileBoard) {
        sfmJob?.cancel()
        sfmLoading = false
        sfmError = ""
        sfmBoard = board
        val cached = sfmCache[board].fresh()
        sfmItems = cached?.items.orEmpty()
        sfmNextPage = cached?.nextPage
        if (cached == null) loadSfm(refresh = true)
    }

    fun loadSfm(refresh: Boolean = false) {
        if (sfmLoading || !accepted || source != DiscoverySource.SFM_COMPILE) return
        val board = sfmBoard
        val resetting = refresh || sfmItems.isEmpty()
        val page = if (resetting) 1 else sfmNextPage ?: return
        sfmLoading = true
        sfmError = ""
        sfmJob = scope.launch {
            try {
                val result = fetchSfmCompile(board, page)
                ensureActive()
                val prior = if (resetting) emptyList() else sfmItems
                val combined = (prior + result.items).distinctBy { it.id }
                val next = result.nextPage?.takeIf { combined.size > prior.size }
                sfmItems = combined
                sfmNextPage = next
                val created = if (resetting) now() else sfmCache[board]?.created ?: now()
                sfmCache[board] = Cached(SfmCompilePage(combined, next), created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                sfmError = (e as? IOException)?.message?.takeIf { it.startsWith("SFMCompile") }
                    ?: "SFMCompile 加载失败，请检查网络/代理或稍后重试"
            } finally {
                if (isActive) sfmLoading = false
            }
        }
    }

    fun enrichEntry(entry: VideoEntry): VideoEntry {
        val clip = findClip(entry.id, entry.src)
        if (clip != null) {
            return entry.copy(
                tweetUrl = clip.tweetUrl.ifBlank { entry.tweetUrl },
                tweetAccount = clip.author.ifBlank { entry.tweetAccount },
                authorUrl = clip.authorUrl.ifBlank { entry.authorUrl },
                durationSec = clip.duration ?: entry.durationSec,
            )
        }
        val item = idols.find { it.id == entry.id && it.url == entry.src }
            ?: sfmItems.find { it.id == entry.id && it.url == entry.src }
        if (item != null) {
            return entry.copy(durationSec = item.duration ?: entry.durationSec)
        }
        return entry
    }

    fun resolveClipSource(clip: RankedClip, onDone: (String) -> Unit = {}) {
        if (clip.clipId.isBlank() || clip.clipId in resolvingClipIds) return
        resolvingClipIds = resolvingClipIds + clip.clipId
        resolveJobs.removeAll { it.isCompleted }
        resolveJobs += scope.launch {
            try {
                val links = resolveClipTweet(clip.clipId)
                if (links.tweetUrl.isNotEmpty()) {
                    clips = clips?.let { current ->
                        val updated = current.items.map { row ->
                            if (row.clipId == clip.clipId) {
                                row.copy(
                                    tweetUrl = links.tweetUrl,
                                    author = row.author.ifBlank { links.tweetAccount },
                                    authorUrl = row.authorUrl.ifBlank { links.authorUrl },
                                )
                            } else row
                        }
                        ClipPage(updated, current.nextOffset)
                    }
                    val key = clipBoard to clipBoard.effectiveSort(clipSort)
                    clipCache[key]?.let { cached ->
                        clipCache[key] = cached.copy(
                            data = cached.data.copy(items = cached.data.items.map { row ->
                                if (row.clipId == clip.clipId) {
                                    row.copy(
                                        tweetUrl = links.tweetUrl,
                                        author = row.author.ifBlank { links.tweetAccount },
                                        authorUrl = row.authorUrl.ifBlank { links.authorUrl },
                                    )
                                } else row
                            }),
                        )
                    }
                    onDone("已补全原帖链接")
                } else {
                    onDone("未获取到原帖链接")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onDone("获取原帖失败：${e.message ?: "网络错误"}")
            } finally {
                // After close() the same clip may already be looked up again by a new session.
                if (isActive) resolvingClipIds = resolvingClipIds - clip.clipId
            }
        }
    }

    // ── Shared playback feedback ──

    fun itemMissing(url: String) {
        if (accepted) unavailable = unavailable + url
    }

    fun itemReady(url: String, durationMs: Long) {
        if (url in unavailable) unavailable = unavailable - url
        if (durationMs <= 0L) return
        val seconds = (durationMs / 1000L).coerceAtLeast(1L)
        if (idols.any { it.url == url && it.duration == null }) {
            idols = idols.map { if (it.url == url) it.copy(duration = seconds) else it }
            idolCache[idolBoard]?.let { idolCache[idolBoard] = it.copy(data = it.data.copy(items = idols)) }
        }
        if (sfmItems.any { it.url == url && it.duration == null }) {
            sfmItems = sfmItems.map { if (it.url == url) it.copy(duration = seconds) else it }
            sfmCache[sfmBoard]?.let { sfmCache[sfmBoard] = it.copy(data = it.data.copy(items = sfmItems)) }
        }
        clips?.takeIf { page -> page.items.any { it.videoUrl == url && it.duration == null } }?.let { page ->
            val updated = page.items.map { if (it.videoUrl == url && it.duration == null) it.copy(duration = seconds) else it }
            clips = page.copy(items = updated)
            val key = clipBoard to clipBoard.effectiveSort(clipSort)
            clipCache[key]?.let { clipCache[key] = it.copy(data = it.data.copy(items = updated)) }
        }
    }
}
