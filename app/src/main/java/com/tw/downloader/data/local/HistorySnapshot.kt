package com.tw.downloader.data.local

import com.tw.downloader.data.model.AuthorRecord
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.HistoryRecord
import com.tw.downloader.data.model.HistoryStats
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoStatus

/** Index the entire history, not just the 200 most recent rows shown in the manager. */
internal data class HistorySnapshot(
    val records: List<HistoryRecord> = emptyList(),
    val stats: HistoryStats = HistoryStats(),
    val follows: List<AuthorRecord> = emptyList(),
    val blocks: List<AuthorRecord> = emptyList(),
    val statuses: Map<String, String> = emptyMap(),
) {
    private val relations = follows.associate { it.handle to AuthorRelation.FOLLOW } +
        blocks.associate { it.handle to AuthorRelation.BLOCK }

    fun relation(handle: String): AuthorRelation =
        relations[handle.trim().trimStart('@').lowercase()] ?: AuthorRelation.NONE

    fun enrich(item: MediaItem): MediaItem {
        val status = statuses[item.id] ?: statuses[item.urlCd]
        val downloaded = status == VideoStatus.DOWNLOADED || statuses[item.urlCd] == VideoStatus.DOWNLOADED
        return item.copy(
            downloaded = downloaded,
            deletedBefore = status == VideoStatus.DELETED && !downloaded,
            ignored = status == VideoStatus.IGNORED,
            authorRelation = relation(item.tweetAccount),
        )
    }
}
