package com.tw.downloader.viewmodel

import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import com.tw.downloader.data.model.ResumePolicy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.model.SeenFilter
import com.tw.downloader.data.model.SeenPeriod
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.withCurrentId
import kotlinx.serialization.Serializable

/** The visible recents list is deliberately much smaller than the feed's timestamp-only index. */
internal class PlaybackHistory(
    private val now: () -> Long = System::currentTimeMillis,
    private val save: (Snapshot) -> Unit = {},
) {
    @Serializable
    data class Record(val video: VideoEntry, val positionMs: Long, val durationMs: Long) {
        val resumeMs: Long get() = positionMs.takeIf {
            durationMs >= 30_000 && it >= 5_000 && durationMs - it >= 5_000 && it < durationMs * .95
        } ?: 0L
        fun resumePosition(policy: ResumePolicy): Long = when (policy) {
            ResumePolicy.AUTO -> resumeMs
            ResumePolicy.LONG_ONLY -> if (durationMs >= 300_000L) resumeMs else 0L
            ResumePolicy.RESTART -> 0L
        }
        val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    @Serializable
    data class Seen(val watchedAt: Long, val finishedAt: Long = 0L)

    @Serializable
    data class Snapshot(val records: List<Record> = emptyList(), val seen: Map<String, Seen> = emptyMap())

    private val startedAt = now()
    private var cleared = false
    var incognito by mutableStateOf(false)
    var persistent by mutableStateOf(true)
        private set
    var records by mutableStateOf(emptyList<Record>())
        private set
    private var seen by mutableStateOf(emptyMap<String, Seen>())

    fun restore(snapshot: Snapshot) {
        if (cleared || !persistent) return
        val hasChanges = records.isNotEmpty()
        records = (records + snapshot.records.map { it.copy(video = it.video.withCurrentId()) })
            .distinctBy { it.video.likeKey }.take(50)
        seen = snapshot.seen + seen
        if (hasChanges) persist()
    }

    fun setPersistence(enabled: Boolean) {
        if (persistent == enabled) return
        persistent = enabled
        if (enabled) persist() else {
            cleared = true
            save(Snapshot())
        }
    }

    private fun persist() { if (persistent) save(Snapshot(records, seen)) }

    fun find(video: VideoEntry) = if (incognito) null else records.firstOrNull { it.video.likeKey == video.likeKey }

    fun hiddenIds(filter: SeenFilter, period: SeenPeriod): Set<String> {
        if (filter == SeenFilter.ALL) return emptySet()
        val cutoff = when (period) {
            SeenPeriod.SESSION -> startedAt
            SeenPeriod.ALWAYS -> 0L
            else -> now() - period.days * 86_400_000L
        }
        return seen.filterValues {
            val time = if (filter == SeenFilter.FINISHED) it.finishedAt else it.watchedAt
            time > 0 && time >= cutoff
        }.keys
    }

    private fun seenKeys(video: VideoEntry): List<String> =
        listOf(video.id, video.urlCd).filter { it.isNotBlank() }.distinct()

    private fun markSeen(video: VideoEntry, time: Long, finished: Boolean, keepNewer: Boolean = false) {
        val keys = seenKeys(video)
        if (keys.isEmpty()) return
        val updated = LinkedHashMap(seen)
        for (key in keys) {
            val previous = updated.remove(key)
            val watched = if (keepNewer) maxOf(time, previous?.watchedAt ?: 0L) else time
            val done = if (finished) (if (keepNewer) maxOf(time, previous?.finishedAt ?: 0L) else time) else previous?.finishedAt ?: 0L
            updated[key] = Seen(watched, done)
        }
        while (updated.size > 5000) updated.remove(updated.keys.first())
        seen = updated
    }

    fun rememberPosition(video: VideoEntry, positionMs: Long, durationMs: Long, playedMs: Long = positionMs) {
        if (incognito || playedMs < 2_000) return
        val record = Record(video, positionMs.coerceAtLeast(0), durationMs)
        records = listOf(record) + records.filterNot { it.video.likeKey == video.likeKey }.take(49)
        if (!video.isNas && (!video.isLocal || video.hasDownloadRecord)) {
            markSeen(video, now(), record.progress >= .9f)
        }
        persist()
    }

    fun removeDeletedFiles(uris: Set<String>) {
        records = records.filterNot { it.video.isLocal && it.video.src in uris }
        persist()
    }

    fun mergeRecents(imported: List<Record>) {
        if (!persistent || incognito) return
        records = (records + imported).distinctBy { it.video.likeKey }.take(50)
        persist()
    }

    // ── Sync with other devices ──

    fun watchedAt(video: VideoEntry): Long = seenKeys(video).maxOfOrNull { seen[it]?.watchedAt ?: 0L } ?: 0L

    /** The caller already checked that this is newer than what was watched here. Local files keep their places. */
    fun applySynced(record: Record, time: Long, finished: Boolean) {
        if (!persistent || incognito) return
        val rest = records.filterNot { it.video.likeKey == record.video.likeKey }
        val older = rest.indexOfFirst { watchedAt(it.video) in 1L until time }
        val index = if (older < 0) rest.size else older
        records = (rest.take(index) + record + rest.drop(index)).take(50)
        markSeen(record.video, time, finished, keepNewer = true)
        persist()
    }

    fun removeSynced(videoId: String) {
        val removed = records.filter {
            !it.video.isLocal && !it.video.isNas &&
                (it.video.id == videoId || (it.video.provider == XTOK_NAS_SOURCE && it.video.urlCd == videoId))
        }
        val removedKeys = removed.flatMapTo(mutableSetOf()) { seenKeys(it.video) }.apply { add(videoId) }
        records = records - removed.toSet()
        seen = seen - removedKeys
        persist()
    }

    fun clear() {
        cleared = true
        records = emptyList()
        seen = emptyMap()
        save(Snapshot())
    }
}

internal fun List<VideoEntry>.sameSourceAs(video: VideoEntry) = filter {
    it.isLocal == video.isLocal && it.isNas == video.isNas && it.nasSourceKey == video.nasSourceKey
}
