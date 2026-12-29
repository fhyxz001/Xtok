package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

/** A consent and results session, never persisted or mixed with the Pektino cursor. */
internal class DiscoverySession(
    private val scope: CoroutineScope,
    private val fetch: suspend (ClipBoard, Int) -> ClipPage,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class Cached<T>(val data: T, val created: Long)
    private fun <T> Cached<T>?.fresh() = this?.takeIf { now() - it.created < 15 * 60_000 }?.data
    private val clipCache = mutableMapOf<ClipBoard, Cached<ClipPage>>()
    private val idolCache = mutableMapOf<IdolBoard, Cached<List<MediaItem>>>()
    private var nextIdolRequest = Long.MIN_VALUE
    private var idolBlockedUntil = Long.MIN_VALUE
    private var request: Job? = null
    var source by mutableStateOf(DiscoverySource.PEKTINO)
        private set
    var accepted by mutableStateOf(false)
        private set
    var clipBoard by mutableStateOf(ClipBoard.DAY)
        private set
    var clips by mutableStateOf<ClipPage?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var idolBoard by mutableStateOf(IdolBoard.WEEK)
        private set
    var idols by mutableStateOf(emptyList<MediaItem>())
        private set
    var unavailable by mutableStateOf(emptySet<String>())
        private set

    fun select(next: DiscoverySource) {
        if (source == next) return
        request?.cancel()
        loading = false
        source = next
        if (accepted) loadCurrent()
    }

    fun accept() {
        accepted = true
        loadCurrent()
    }

    private fun loadCurrent() {
        when (source) {
            DiscoverySource.TWI_CLIP -> showClips(clipBoard)
            DiscoverySource.TWI_IDOL -> showIdols(idolBoard)
            else -> Unit
        }
    }

    fun close() {
        select(DiscoverySource.PEKTINO)
        accepted = false
        clipCache.clear()
        idolCache.clear()
        clips = null
        idols = emptyList()
        unavailable = emptySet()
    }

    fun showIdols(board: IdolBoard) {
        idolBoard = board
        idols = idolCache[board].fresh().orEmpty()
    }

    /** The WebView owns its own network stack; rate-limit starting a new ranking document too. */
    suspend fun allowIdolPage(): Boolean {
        if (now() < idolBlockedUntil) return false
        if (now() < nextIdolRequest) kotlinx.coroutines.delay(nextIdolRequest - now())
        if (!accepted || source != DiscoverySource.TWI_IDOL || now() < idolBlockedUntil) return false
        nextIdolRequest = now() + 1_000
        return true
    }

    fun pauseIdolRequests() {
        idolBlockedUntil = now() + 15 * 60_000
    }

    fun readIdols(board: IdolBoard, items: List<MediaItem>) {
        if (!accepted || source != DiscoverySource.TWI_IDOL || idolBoard != board || items.isEmpty()) return
        idols = items
        idolCache[board] = Cached(items, now())
    }

    fun idolMissing(url: String) {
        if (accepted) unavailable = unavailable + url
    }

    fun idolReady(url: String, durationMs: Long) {
        if (url in unavailable) unavailable = unavailable - url
        if (durationMs <= 0 || idols.none { it.url == url && it.duration == null }) return
        idols = idols.map { if (it.url == url) it.copy(duration = (durationMs / 1000).coerceAtLeast(1)) else it }
        idolCache[idolBoard]?.let { idolCache[idolBoard] = it.copy(data = idols) }
    }

    fun showClips(board: ClipBoard) {
        request?.cancel()
        loading = false
        error = ""
        clipBoard = board
        clips = clipCache[board].fresh()
        if (clips == null) loadClips()
    }

    fun loadClips(refresh: Boolean = false) {
        if (loading || !accepted || source != DiscoverySource.TWI_CLIP) return
        val board = clipBoard
        val previous = if (refresh) null else clips
        val offset = if (previous == null) 0 else previous.nextOffset ?: return
        loading = true
        error = ""
        request = scope.launch {
            try {
                val result = fetch(board, offset)
                ensureActive()
                val prior = previous?.items.orEmpty()
                val combined = (prior + result.items).distinctBy { it.id }
                val page = ClipPage(combined, result.nextOffset?.takeIf { it > offset && combined.size > prior.size })
                clips = page
                val created = if (previous == null) now() else clipCache[board]?.created ?: now()
                clipCache[board] = Cached(page, created)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                error = (e as? IOException)?.message?.takeIf { it.startsWith("TwiClip") } ?: "TwiClip 加载失败，请检查网络或稍后重试"
            } finally {
                if (isActive) loading = false
            }
        }
    }
}
