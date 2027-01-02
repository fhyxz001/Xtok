package com.tw.downloader.data.repository

import android.net.Uri
import com.tw.downloader.TwApp
import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import com.tw.downloader.data.model.*
import com.tw.downloader.data.nas.*
import com.tw.downloader.ui.theme.AppTheme
import com.tw.downloader.viewmodel.PlaybackHistory
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.util.UUID

private const val LIMIT = 16 * 1024 * 1024

/** Explicit allow-list: never serialize preferences, auth, download queues or the file system. */
@Serializable
internal data class AppBackup(
    val version: Int,
    val library: Library,
    val likes: List<LikeRecord>,
    val recents: List<PlaybackHistory.Record>,
    val player: PlayerPrefs,
    val theme: AppTheme,
) {
    private fun mapVideos(map: (VideoEntry) -> VideoEntry?) = copy(
        library = library.copy(unavailable = emptySet(), albums = library.albums.map { album ->
            album.copy(videos = album.videos.mapNotNull(map))
        }),
        likes = likes.mapNotNull { record -> map(record.video)?.let { record.copy(video = it) } },
        recents = recents.mapNotNull { record -> map(record.video)?.let { record.copy(video = it) } },
    )

    fun portable() = mapVideos { video ->
        when {
            video.isNas -> video.copy(src = "", poster = "")
            video.isLocal -> video.copy(poster = "")
            else -> video.copy(poster = video.poster.takeIf { it.toHttpUrlOrNull() != null }.orEmpty())
        }
    }

    fun validated(connections: List<NasConnection>): AppBackup {
        require(version == 1 && player.playbackRate in PLAYBACK_SPEEDS && player.holdSpeed in HOLD_SPEEDS && player.sensitivity in .5f..2f)
        require(library.albums.map { it.id }.distinct().size == library.albums.size)
        require(library[FAVORITES] != null && library[LATER] != null)
        require(library.albums.all { it.name.isNotBlank() && it.name.length <= 40 && (it.builtIn || UUID.fromString(it.id).toString() == it.id) })
        require(library.recent.size <= 12 && library.recent.all { it.length <= 120 })
        require(library.marks.all { (key, marks) -> key.isNotBlank() && marks.all { it.positionMs >= 0 && it.note.length <= 60 } })
        require(recents.size <= 50 && recents.all { it.positionMs >= 0 })
        val sources = connections.associateBy { it.sourceKey() }
        return mapVideos { video ->
            require(!(video.isLocal && video.isNas))
            when {
                video.isNas -> {
                    // Never give a URL supplied by a backup to an authenticated data source.
                    val conn = sources[video.nasSourceKey] ?: return@mapVideos null
                    val path = video.nasPath.ifEmpty { return@mapVideos null }
                    require(validNasPath(path) && isVideoFileName(path) && video.id.startsWith("nas:"))
                    require(UUID.fromString(video.id.substring(4)).toString() == video.id.substring(4))
                    val entry = NasEntry(path, video.title, false).video(conn)
                    entry.copy(id = video.id, durationSec = video.durationSec)
                }
                video.isLocal -> {
                    require(video.src.startsWith("content://"))
                    video.copy(poster = "", nasSourceKey = "", nasPath = "")
                }
                else -> {
                    val url = requireNotNull(video.src.toHttpUrlOrNull())
                    require(url.username.isEmpty() && url.password.isEmpty())
                    val poster = video.poster.takeIf { it.isNotBlank() }?.let { requireNotNull(it.toHttpUrlOrNull()) }
                    if (video.provider == XTOK_NAS_SOURCE) {
                        // Opened through the connected NAS by media key, never at the address in the file.
                        if (!url.encodedPath.startsWith("/api/xtok/")) return@mapVideos null
                    } else if (isLanHost(url.host) || poster != null && isLanHost(poster.host)) {
                        // A shared backup must not make this phone call a router or another device at home.
                        return@mapVideos null
                    }
                    video.copy(nasSourceKey = "", nasPath = "")
                }
            }
        }
    }
}

internal fun Library.mergeBackup(other: Library): Library {
    val combined = albums.toMutableList()
    for (album in other.albums) {
        val existing = combined.indexOfFirst { it.id == album.id || (!album.builtIn && !it.builtIn && it.name.equals(album.name, true)) }
        if (existing >= 0) combined[existing] = combined[existing].add(album.videos)
        else combined += album.copy(videos = album.videos.distinctBy { it.likeKey })
    }
    val points = marks.toMutableMap()
    other.marks.forEach { (key, incoming) ->
        points[key] = (points[key].orEmpty() + incoming).distinctBy { it.positionMs }.sortedBy { it.positionMs }
    }
    return copy(albums = combined, recent = (recent + other.recent).distinct().take(12), marks = points)
}

internal suspend fun exportBackup(app: TwApp, vm: WaterfallViewModel, uri: Uri) {
    check(app.library.loaded)
    val history = vm.playbackHistory
    val library = if (history.incognito) app.library.state.copy(recent = emptyList()) else app.library.state
    val recents = if (history.persistent && !history.incognito) history.records else emptyList()
    val snapshot = AppBackup(1, library, app.likeStore.load(), recents, vm.playerPrefs, app.personal.theme)
    withContext(Dispatchers.IO) {
        val bytes = Json.encodeToString(snapshot.portable()).encodeToByteArray()
        require(bytes.size <= LIMIT)
        checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }
}

internal suspend fun readBackup(app: TwApp, uri: Uri): AppBackup = withContext(Dispatchers.IO) {
    val bytes = ByteArrayOutputStream()
    checkNotNull(app.contentResolver.openInputStream(uri)).use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= LIMIT)
            bytes.write(buffer, 0, count)
        }
    }
    val backup = nasJson.decodeFromString<AppBackup>(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
    backup.validated(NasStore(app).loadConnections())
}
