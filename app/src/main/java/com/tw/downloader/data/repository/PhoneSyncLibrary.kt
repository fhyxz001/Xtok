package com.tw.downloader.data.repository

import com.tw.downloader.TwApp
import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.LikeRecord
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.nasVideo
import com.tw.downloader.data.nas.SyncChange
import com.tw.downloader.data.nas.SyncKind
import com.tw.downloader.data.nas.SyncLibrary
import com.tw.downloader.data.nas.flag
import com.tw.downloader.data.nas.long
import com.tw.downloader.data.nas.mediaKey
import com.tw.downloader.data.nas.text
import com.tw.downloader.data.nas.video
import com.tw.downloader.data.nas.videoData
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.PlaybackHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val handlePattern = Regex("[a-z0-9_]{1,30}")

internal fun progressData(record: PlaybackHistory.Record): JsonObject? = record.video.sharedData()?.let { base ->
    JsonObject(base + mapOf(
        "position_ms" to JsonPrimitive(record.positionMs),
        "duration_ms" to JsonPrimitive(record.durationMs),
        "finished" to JsonPrimitive(record.progress >= .9f),
    ))
}

internal fun authorData(handle: String, relation: AuthorRelation) = JsonObject(mapOf(
    "handle" to JsonPrimitive(handle), "relation" to JsonPrimitive(relation.key)))

/** The ID other devices know this video by, or null for a file that only this phone can open. */
internal fun VideoEntry.sharedId(): String? = when {
    nasVideo() != null -> id
    provider == XTOK_NAS_SOURCE -> urlCd.takeIf { it.isNotBlank() }
    else -> null
}

/** A file that exists only on the NAS has no public address, so it is shared by its media key. */
internal fun VideoEntry.sharedData(): JsonObject? = nasVideo()?.let { videoData(it) }
    ?: src.toHttpUrlOrNull()?.takeIf { sharedId() != null }?.let { mediaKey(it) }?.let { key ->
        JsonObject(mapOf("media_key" to JsonPrimitive(key), "title" to JsonPrimitive(title.take(300)),
            "author" to JsonPrimitive(tweetAccount.take(64)), "duration" to JsonPrimitive(durationSec)))
    }

/** Files on the phone and on network shares stay here; only videos another device can also open are shared. */
internal class PhoneSyncLibrary(private val app: TwApp) : SyncLibrary {
    private fun change(kind: SyncKind, video: VideoEntry, time: Long): SyncChange? {
        return SyncChange(kind.code, video.sharedId() ?: return null, time, data = video.sharedData() ?: return null)
    }

    private fun SyncChange.entry(): VideoEntry? = video()?.toEntry() ?: app.nasDownloads.video(this)

    override suspend fun snapshot(kind: SyncKind, now: Long): List<SyncChange> = when (kind) {
        SyncKind.LIKE -> app.likeStore.load().mapNotNull { change(kind, it.video, (it.likedAt / 1000).coerceIn(1, now)) }
        SyncKind.LATER -> app.library.current()[LATER]?.videos.orEmpty().mapNotNull { change(kind, it, now) }
        SyncKind.PROGRESS -> app.playbackStore.history.takeIf { it.persistent }?.let { history ->
            history.records.mapNotNull { record ->
                val id = record.video.sharedId() ?: return@mapNotNull null
                val time = history.watchedAt(record.video) / 1000
                progressData(record)?.takeIf { time > 0 }?.let { SyncChange(kind.code, id, time.coerceAtMost(now), data = it) }
            }
        }.orEmpty()
        SyncKind.AUTHOR -> withContext(Dispatchers.IO) { app.repo.historyDb.listAuthors() }.let { (follows, blocks) ->
            (follows + blocks).map { author ->
                val time = FormatUtils.parseTimestampMs(author.createdAt)?.div(1000)?.coerceIn(1, now) ?: now
                SyncChange(kind.code, author.handle, time, data = authorData(author.displayHandle, AuthorRelation.fromKey(author.relation)))
            }
        }
    }.distinctBy { it.key }

    override suspend fun apply(kind: SyncKind, changes: List<SyncChange>): Int = when (kind) {
        SyncKind.LIKE -> likes(changes)
        SyncKind.LATER -> later(changes)
        SyncKind.PROGRESS -> progress(changes)
        SyncKind.AUTHOR -> authors(changes)
    }

    private suspend fun likes(changes: List<SyncChange>): Int {
        val current = app.likeStore.load().filter { it.video.sharedId() != null }.groupBy { it.video.sharedId() }
        var added = 0
        for (change in changes) {
            val here = current[change.key].orEmpty()
            if (change.deleted) here.forEach { app.likeStore.save(it, false) }
            else if (here.isEmpty()) {
                val video = change.entry() ?: continue
                app.likeStore.save(LikeRecord(video, change.updatedAt * 1000), true)
                added++
            }
        }
        return added
    }

    private suspend fun later(changes: List<SyncChange>): Int {
        val removed = changes.filter { it.deleted }.mapTo(hashSetOf()) { it.key }
        val videos = changes.filterNot { it.deleted }.sortedBy { it.updatedAt }.mapNotNull { it.entry() }
        var added = 0
        app.library.applySynced { library ->
            library.edit(LATER) { album ->
                val kept = album.videos.filterNot { it.sharedId() in removed }
                val next = (kept + videos).distinctBy { it.likeKey }
                added = next.size - kept.size
                album.copy(videos = next)
            }
        }
        return added
    }

    private fun progress(changes: List<SyncChange>): Int {
        for (change in changes) {
            if (change.deleted) { app.playbackStore.removeSynced(change.key); continue }
            val video = change.entry() ?: continue
            val duration = change.long("duration_ms")
            val position = change.long("position_ms")
            if (duration < 0 || position < 0) continue
            app.playbackStore.applySynced(PlaybackHistory.Record(video, position, duration), change.updatedAt * 1000, change.flag("finished"))
        }
        return changes.size
    }

    private suspend fun authors(changes: List<SyncChange>): Int = withContext(Dispatchers.IO) {
        val (follows, blocks) = app.repo.historyDb.listAuthors()
        val here = (follows + blocks).associateBy { it.handle }
        for (change in changes) {
            if (!handlePattern.matches(change.key)) continue
            val relation = if (change.deleted) AuthorRelation.NONE else AuthorRelation.fromKey(change.text("relation"))
            if (relation == AuthorRelation.NONE && !change.deleted) continue
            val handle = change.text("handle").trim().trimStart('@').takeIf { it.equals(change.key, ignoreCase = true) } ?: change.key
            // Saving replaces the whole row. Notes are written on this phone only and must survive.
            val saved = here[change.key]
            if (saved == null || saved.relation != relation.key) app.repo.historyDb.setAuthorRelation(handle, relation, saved?.note.orEmpty())
        }
        changes.size
    }
}
