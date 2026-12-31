package com.tw.downloader.data.repository

import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

internal data class DuplicateScan(val groups: List<List<LocalMediaItem>>, val skipped: Int)

/** Never infer equality from names, duration or a sampled prefix. Only same-size candidates require I/O. */
internal suspend fun findDuplicates(
    videos: List<LocalMediaItem>,
    open: (String) -> InputStream?,
    progress: (Int, Int) -> Unit = { _, _ -> },
): DuplicateScan {
    val distinct = videos.distinctBy { it.uri }
    val candidates = distinct.groupBy { it.sizeBytes }.filter { it.key > 0 && it.value.size > 1 }.values.flatten()
    var skipped = distinct.count { it.sizeBytes <= 0 }
    val matches = linkedMapOf<Pair<Long, List<Byte>>, MutableList<LocalMediaItem>>()
    val buffer = ByteArray(128 * 1024)
    for ((i, item) in candidates.withIndex()) {
        coroutineContext.ensureActive()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            checkNotNull(open(item.uri)).use { stream ->
                while (true) {
                    coroutineContext.ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    bytes += n
                }
            }
            check(bytes == item.sizeBytes)
            matches.getOrPut(bytes to digest.digest().toList()) { mutableListOf() }.add(item)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            skipped++
        }
        progress(i + 1, candidates.size)
    }
    return DuplicateScan(matches.values.filter { it.size > 1 }, skipped)
}

internal enum class SearchScope(val label: String) {
    CURRENT("当前列表"), ALL("全部"), ONLINE("在线索引"), LOCAL("本地"), NAS("NAS"), SAVED("收藏"), AUTHOR("作者")
}
internal val VideoEntry.source get() = when { isNas -> SearchScope.NAS; isLocal -> SearchScope.LOCAL; else -> SearchScope.ONLINE }
internal fun searchTerms(query: String) = query.trim().split(Regex("\\s+")).map { it.removePrefix("@") }.filter { it.isNotBlank() }.distinct()
internal data class SearchHit(val video: VideoEntry, val file: String, val albums: List<String>) {
    val text = listOf(video.title, video.id, video.urlCd, video.tweetAccount, video.nasPath, file, albums.joinToString(" ")).joinToString(" ")
}

internal fun searchLibrary(
    query: String, scope: SearchScope, library: Library, local: List<LocalMediaItem>, catalog: List<VideoEntry>,
): List<SearchHit> {
    val words = searchTerms(query)
    if (words.isEmpty()) return emptyList()
    val names = library.albums.flatMap { album -> album.videos.map { it.likeKey to album.name } }.groupBy({ it.first }, { it.second })
    val files = local.associateBy { it.uri }
    val sources = local.asSequence().map { it.toVideoEntry() } + catalog.asSequence() + library.albums.asSequence().flatMap { it.videos }
    return sources.filter { when (scope) {
        SearchScope.ALL -> true
        SearchScope.SAVED -> it.likeKey in names
        SearchScope.AUTHOR -> it.tweetAccount.isNotBlank()
        else -> it.source == scope
    } }.map { video ->
        val file = files[video.src]?.displayName ?: video.src.substringBefore('?').substringAfterLast('/')
        SearchHit(video, file, names[video.likeKey].orEmpty())
    }.filter { hit ->
        val text = if (scope == SearchScope.AUTHOR) hit.video.tweetAccount else hit.text
        words.all { text.contains(it, ignoreCase = true) }
    }.distinctBy { it.video.likeKey }.toList()
}
