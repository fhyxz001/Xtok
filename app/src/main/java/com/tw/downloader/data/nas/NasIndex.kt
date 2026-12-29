package com.tw.downloader.data.nas

import com.tw.downloader.data.model.VideoEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

internal fun validNasPath(path: String) = path.isEmpty() || path.split('/').all { part ->
    part.isNotBlank() && part != "." && part != ".." && part.none { it == '\\' || it == ':' || it.isISOControl() }
}

internal fun under(path: String, root: String) = root.isEmpty() || path == root || path.startsWith("$root/")

/** Only publish a full scan. In particular, a disconnected share is not an empty folder. */
internal suspend fun scanNas(roots: Set<String>, list: suspend (String) -> List<NasEntry>,
                             progress: (Int, Int) -> Unit = { _, _ -> }): List<NasEntry> {
    require(roots.all(::validNasPath))
    val pending = ArrayDeque(roots)
    val visited = hashSetOf<String>()
    val videos = linkedMapOf<String, NasEntry>()
    while (pending.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val folder = pending.removeFirst()
        if (!visited.add(folder)) continue
        check(visited.size <= 50_000 && folder.length <= 4096)
        for (entry in list(folder)) {
            if (!validNasPath(entry.path) || entry.path.isEmpty() || entry.path.substringBeforeLast('/', "") != folder) continue
            if (entry.isDirectory) pending.addLast(entry.path)
            else if (isVideoFileName(entry.name)) videos[entry.path] = entry
        }
        progress(visited.size, videos.size)
    }
    return videos.values.sortedByDescending { it.modifiedMs }
}

@Serializable
internal data class NasIndex(val roots: Set<String> = emptySet(), val videos: List<NasEntry> = emptyList(),
                             val offline: Map<String, NasEntry> = emptyMap()) {
    fun removeRoot(root: String): NasIndex {
        val next = roots - root
        return copy(roots = next, videos = videos.filter { entry -> next.any { under(entry.path, it) } })
    }
}

internal fun NasEntry.video(conn: NasConnection, poster: String = "", duration: Long? = null) = VideoEntry(
    id = "nas:${cacheKey(conn)}",
    src = when (conn.protocol) {
        NasProtocol.WEBDAV -> NasUrls.webdavFileUrl(conn, path)
        NasProtocol.OPENLIST -> NasUrls.openListDirectUrl(conn, path, sign)
        NasProtocol.SMB -> NasUrls.smbUri(conn, path)
    },
    title = name, poster = poster, durationSec = duration?.let { (it / 1000L).coerceAtLeast(1L) },
    isNas = true, nasSourceKey = conn.sourceKey(), nasPath = path,
)
