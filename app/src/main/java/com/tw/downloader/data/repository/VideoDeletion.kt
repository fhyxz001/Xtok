package com.tw.downloader.data.repository

import com.tw.downloader.data.model.LocalMediaItem

sealed interface DeleteOutcome<out Permission> {
    data object Success : DeleteOutcome<Nothing>
    data class NeedPermission<P>(val request: P) : DeleteOutcome<P>
    data class Failed(val error: String) : DeleteOutcome<Nothing>
}

internal data class DeleteSummary(val deleted: Set<String>, val failed: Int, val skipped: Int)

/** A recoverable permission grants access, not proof of deletion. Retry that URI only once. */
internal suspend fun <P> deleteVideos(
    targets: List<LocalMediaItem>,
    delete: suspend (LocalMediaItem) -> DeleteOutcome<P>,
    authorize: suspend (P) -> Boolean,
): DeleteSummary {
    val unique = targets.distinctBy { it.uri }
    val deleted = mutableSetOf<String>()
    var failed = 0
    for (item in unique) {
        var outcome = delete(item)
        if (outcome is DeleteOutcome.NeedPermission) {
            if (!authorize(outcome.request)) break
            outcome = delete(item)
        }
        if (outcome == DeleteOutcome.Success) deleted += item.uri else failed++
    }
    return DeleteSummary(deleted, failed, unique.size - deleted.size - failed)
}
