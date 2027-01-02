package com.tw.downloader.data.player

import com.tw.downloader.data.model.VideoEntry

/**
 * A source change keeps the queue entry (and its like/history key) intact.
 * [address] is the exact file or link the user picked, already looked up.
 */
internal class PlaybackRequest(
    val onlineOnly: Boolean = false,
    val positionMs: Long? = null,
    val committedAt: Long? = null,
    val address: String? = null,
) {
    suspend fun resolve(video: VideoEntry, lookup: suspend (String, String) -> String?): String {
        if (address != null) return address
        if (onlineOnly || video.isLocal || video.isNas) return video.src
        return lookup(video.id, video.urlCd) ?: video.src
    }
}
