package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.*
import com.tw.downloader.utils.FormatUtils

/** Drafted in the filter sheet, then applied together so only one server request can be triggered. */
internal data class FeedFilters(
    val category: String = "",
    val sort: WaterfallSort = WaterfallSort.DEFAULT,
    val minDuration: Int = 0,
    val onlyUndownloaded: Boolean = false,
    val seenFilter: SeenFilter = SeenFilter.WATCHED,
    val seenPeriod: SeenPeriod = SeenPeriod.WEEK,
    val onlyFollowed: Boolean = false,
    val showHidden: Boolean = false,
    val author: String = "",
) {
    fun query(range: FeedRange, perPage: Int) = FeedQuery(range, category, sort.serverSort, perPage)

    fun applyTo(items: List<MediaItem>, search: String, hiddenIds: Set<String> = emptySet()): List<MediaItem> {
        val filtered = items.filter { item ->
            (seenFilter == SeenFilter.ALL || (item.id !in hiddenIds && item.urlCd !in hiddenIds)) &&
                (showHidden || (!item.ignored && item.authorRelation != AuthorRelation.BLOCK)) &&
                (!onlyUndownloaded || !item.downloaded) &&
                (!onlyFollowed || item.authorRelation == AuthorRelation.FOLLOW) &&
                (minDuration == 0 || (item.duration ?: 0L) >= minDuration) &&
                (author.isEmpty() || item.tweetAccount.trimStart('@').equals(author, ignoreCase = true)) &&
                matchesSearch(search, item.tweetAccount, item.title, item.id)
        }
        return when (sort) {
            WaterfallSort.DEFAULT -> filtered
            WaterfallSort.PV -> filtered.sortedByDescending { it.pv ?: 0L }
            WaterfallSort.FAVORITE -> filtered.sortedByDescending { it.favorite ?: 0L }
            WaterfallSort.NEWEST -> filtered.sortedByDescending { FormatUtils.parseTimestampMs(it.postedAt) ?: 0L }
            WaterfallSort.DURATION_DESC -> filtered.sortedByDescending { it.duration ?: 0L }
            WaterfallSort.DURATION_ASC -> filtered.sortedBy { it.duration ?: Long.MAX_VALUE }
        }
    }
}

internal fun matchesSearch(search: String, author: String, vararg fields: String): Boolean {
    val keyword = search.trim()
    if (keyword.isEmpty()) return true
    val handle = author.trimStart('@')
    if (keyword.startsWith('@')) return handle.isNotEmpty() && handle.contains(keyword.drop(1), ignoreCase = true)
    return handle.contains(keyword, ignoreCase = true) || fields.any { it.contains(keyword, ignoreCase = true) }
}

/** The current-list search and its applied grid filter must return the same entries. */
internal fun MediaItem.matchesDiscovery(query: String): Boolean =
    query.trim().split(Regex("\\s+")).all { word -> matchesSearch(word, tweetAccount, title, id, urlCd) }
