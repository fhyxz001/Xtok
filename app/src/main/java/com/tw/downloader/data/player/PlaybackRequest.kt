package com.tw.downloader.data.player

import com.tw.downloader.data.model.VideoEntry

/** A source change keeps the queue entry (and its like/history key) intact. */
internal class PlaybackRequest(
    val onlineOnly: Boolean = false,
    val positionMs: Long? = null,
    val committedAt: Long? = null,
) {
    suspend fun resolve(video: VideoEntry, lookup: suspend (String, String) -> String?): String {
        if (onlineOnly || video.isLocal || video.isNas) return video.src
        return lookup(video.id, video.urlCd) ?: video.src
    }
}
