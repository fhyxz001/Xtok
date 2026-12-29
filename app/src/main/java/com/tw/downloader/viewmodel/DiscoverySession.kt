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

/** A consent and results session for extended discovery sources, never persisted or mixed with Pektino's cursor. */
internal class DiscoverySession(
    private val scope: CoroutineScope,
    private val fetchClips: suspend (ClipBoard, Int, ClipSort) -> ClipPage,
    private val fetchIdols: suspend (IdolBoard, Int, String?, String?) -> IdolPage,
    private val resolveClipTweet: suspend (String) -> SourceLinks = { SourceLinks() },
    private val fetchRedGifs: suspend (RedGifsBoard, Int, Int) -> RedGifsPage = { _, _, _ -> RedGifsPage(emptyList(), null) },
    private val fetchFikFap: suspend (FikFapBoard, Int, String?) -> FikFapPage = { _, _, _ -> FikFapPage(emptyList(), null) },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Cached<T>(val data: T, val created: Long)
    private fun <T> Cached<T>?.fresh() = this?.takeIf { now() - it.created < 15 * 60_000 }?.data

    private val clipCache = mutableMapOf<Pair<ClipBoard, ClipSort>, Cached<ClipPage>>()
    private val idolCache = mutableMapOf<IdolBoard, Cached<IdolPage>>()
    private val redGifsCache = mutableMapOf<RedGifsBoard, Cached<RedGifsPage>>()
    private val fikFapCache = mutableMapOf<FikFapBoard, Cached<FikFapPage>>()
    private var clipJob: Job? = null
    private var idolJob: Job? = null
    private var redGifsJob: Job? = null
    private var fikFapJob: Job? = null
    private var randomSeed = "1"

    var source by mutableStateOf(DiscoverySource.PEKTINO)
        private set
    var accepted by mutableStateOf(false)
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

    // RedGIFs state
    var redGifsBoard by mutableStateOf(RedGifsBoard.POPULAR)
        private set
    var redGifsItems by mutableStateOf(emptyList<MediaItem>())
        private set
    var redGifsNextPage by mutableStateOf<Int?>(null)
        private set
    var redGifsLoading by mutableStateOf(false)
        private set
    var redGifsError by mutableStateOf("")
        private set

    // FikFap state
    var fikFapBoard by mutableStateOf(FikFapBoard.TRENDING)
        private set
    var fikFapItems by mutableStateOf(emptyList<MediaItem>())
        private set
    var fikFapNextAfterId by mutableStateOf<String?>(null)
        private set
    var fikFapLoading by mutableStateOf(false)
        private set
    var fikFapError by mutableStateOf("")
        private set

    var unavailable by mutableStateOf(emptySet<String>())
        private set

    fun select(next: DiscoverySource) {
        if (source == next) return
        clipJob?.cancel()
        idolJob?.cancel()
        redGifsJob?.cancel()
        fikFapJob?.cancel()
        loading = false
        idolLoading = false
        redGifsLoading = false
        fikFapLoading = false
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
            DiscoverySource.REDGIFS -> showRedGifs(redGifsBoard)
            DiscoverySource.FIKFAP -> showFikFap(fikFapBoard)
            DiscoverySource.PEKTINO -> Unit
        }
    }

    fun close() {
        select(DiscoverySource.PEKTINO)
        accepted = false
        clipCache.clear()
        idolCache.clear()
        redGifsCache.clear()
        fikFapCache.clear()
        clips = null
        idols = emptyList()
        idolNextCursor = null
        redGifsItems = emptyList()
        redGifsNextPage = null
        fikFapItems = emptyList()
        fikFapNextAfterId = null
        error = ""
        idolError = ""
        redGifsError = ""
        fikFapError = ""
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
            ?: redGifsItems.find { it.id == id && it.url == url }
            ?: fikFapItems.find { it.id == id && it.url == url }
            ?: clips?.items?.find { it.id == id && it.videoUrl == url }?.toMediaItem()

    // ── RedGIFs ──

    fun showRedGifs(board: RedGifsBoard) {
        redGifsJob?.cancel()
        redGifsLoading = false
        redGifsError = ""
        redGifsBoard = board
        val cached = redGifsCache[board].fresh()
        redGifsItems = cached?.items.orEmpty()
        redGifsNextPage = cached?.nextPage
        if (cached == null) loadRedGifs(refresh = true)
    }

    fun loadRedGifs(refresh: Boolean = false) {
        if (redGifsLoading || !accepted || source != DiscoverySource.REDGIFS) return
        val board = redGifsBoard
        val resetting = refresh || redGifsItems.isEmpty()
        val page = if (resetting) 1 else redGifsNextPage ?: return
        redGifsLoading = true
        redGifsError = ""
        redGifsJob = scope.launch {
            try {
                val result = fetchRedGifs(board, page, 30)
                ensureActive()
                val prior = if (resetting) emptyList() else redGifsItems
                val combined = (prior + result.items).distinctBy { it.id }
                val next = result.nextPage?.takeIf { combined.size > prior.size }
                redGifsItems = combined
                redGifsNextPage = next
                val created = if (resetting) now() else redGifsCache[board]?.created ?: now()
                redGifsCache[board] = Cached(RedGifsPage(combined, next), created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                redGifsError = (e as? IOException)?.message?.takeIf { it.startsWith("RedGIFs") }
                    ?: "RedGIFs 加载失败，请检查网络/代理或稍后重试"
            } finally {
                if (isActive) redGifsLoading = false
            }
        }
    }

    // ── FikFap ──

    fun showFikFap(board: FikFapBoard) {
        fikFapJob?.cancel()
        fikFapLoading = false
        fikFapError = ""
        fikFapBoard = board
        val cached = if (board == FikFapBoard.RANDOM) null else fikFapCache[board].fresh()
        fikFapItems = cached?.items.orEmpty()
        fikFapNextAfterId = cached?.nextAfterId
        if (cached == null) loadFikFap(refresh = true)
    }

    fun loadFikFap(refresh: Boolean = false) {
        if (fikFapLoading || !accepted || source != DiscoverySource.FIKFAP) return
        val board = fikFapBoard
        val resetting = refresh || board == FikFapBoard.RANDOM || fikFapItems.isEmpty()
        val afterId = if (resetting) null else fikFapNextAfterId ?: return
        fikFapLoading = true
        fikFapError = ""
        fikFapJob = scope.launch {
            try {
                val result = fetchFikFap(board, 20, afterId)
                ensureActive()
                val prior = if (resetting) emptyList() else fikFapItems
                val combined = (prior + result.items).distinctBy { it.id }
                val next = result.nextAfterId?.takeIf { combined.size > prior.size }
                fikFapItems = combined
                fikFapNextAfterId = next
                if (board != FikFapBoard.RANDOM) {
                    val created = if (resetting) now() else fikFapCache[board]?.created ?: now()
                    fikFapCache[board] = Cached(FikFapPage(combined, next), created)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                fikFapError = (e as? IOException)?.message?.takeIf { it.startsWith("FikFap") }
                    ?: "FikFap 加载失败，请检查网络/代理或稍后重试"
            } finally {
                if (isActive) fikFapLoading = false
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
        val idol = idols.find { it.id == entry.id && it.url == entry.src }
        if (idol != null) {
            return entry.copy(durationSec = idol.duration ?: entry.durationSec)
        }
        return entry
    }

    fun resolveClipSource(clip: RankedClip, onDone: (String) -> Unit = {}) {
        if (clip.clipId.isBlank() || clip.clipId in resolvingClipIds) return
        resolvingClipIds = resolvingClipIds + clip.clipId
        scope.launch {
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
                resolvingClipIds = resolvingClipIds - clip.clipId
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
        clips?.takeIf { page -> page.items.any { it.videoUrl == url && it.duration == null } }?.let { page ->
            val updated = page.items.map { if (it.videoUrl == url && it.duration == null) it.copy(duration = seconds) else it }
            clips = page.copy(items = updated)
            val key = clipBoard to clipBoard.effectiveSort(clipSort)
            clipCache[key]?.let { clipCache[key] = it.copy(data = it.data.copy(items = updated)) }
        }
    }
}
