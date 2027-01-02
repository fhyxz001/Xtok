package com.tw.downloader.viewmodel

import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun downloadCandidates(
    videos: List<VideoEntry>,
    onlineItems: List<MediaItem>,
    isDownloaded: (String, String) -> Boolean,
): List<MediaItem> {
    val current = onlineItems.associateBy { it.id to it.url }
    return videos.mapNotNull { entry ->
        if (entry.isLocal || entry.isNas || entry.provider == XTOK_NAS_SOURCE || entry.id.isBlank() || isDownloaded(entry.id, entry.urlCd)) return@mapNotNull null
        val url = entry.src.trim()
        if (url.toHttpUrlOrNull() == null) return@mapNotNull null
        // The same tweet ID may point to a different video or rendition in another feed.
        current[entry.id to url] ?: MediaItem(
            id = entry.id, url = url, thumbnail = entry.poster, title = entry.title,
            duration = entry.durationSec, favorite = entry.favorite, pv = entry.pv,
            commentCount = entry.commentCount, postedAt = entry.postedAt, tweetUrl = entry.tweetUrl,
            tweetAccount = entry.tweetAccount, authorUrl = entry.authorUrl, urlCd = entry.urlCd, provider = entry.provider,
        )
    }
}
