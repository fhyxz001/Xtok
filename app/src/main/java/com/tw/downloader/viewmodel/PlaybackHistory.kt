package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.model.VideoEntry

/** Session only: do not persist playback URLs, network paths, or viewing activity to disk. */
internal class PlaybackHistory {
    data class Record(val video: VideoEntry, val positionMs: Long, val durationMs: Long) {
        // Avoid resuming short clips and replay nearly completed videos from the start.
        val resumeMs: Long get() = positionMs.takeIf {
            durationMs >= 30_000 && it >= 5_000 && durationMs - it >= 5_000 && it < durationMs * .95
        } ?: 0L
        val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    var records by mutableStateOf(emptyList<Record>())
        private set

    fun find(video: VideoEntry) = records.firstOrNull { it.video.likeKey == video.likeKey }

    fun rememberPosition(video: VideoEntry, positionMs: Long, durationMs: Long) {
        if (positionMs < 1_000) return
        val record = Record(video, positionMs, durationMs)
        records = listOf(record) + records.filterNot { it.video.likeKey == video.likeKey }.take(49)
    }

    fun removeDeletedFiles(uris: Set<String>) {
        records = records.filterNot { it.video.isLocal && it.video.src in uris }
    }

    fun clear() { records = emptyList() }
}

internal fun List<VideoEntry>.sameSourceAs(video: VideoEntry) = filter {
    it.isLocal == video.isLocal && it.isNas == video.isNas && it.nasSourceKey == video.nasSourceKey
}
