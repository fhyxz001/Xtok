package com.tw.downloader.viewmodel

import androidx.compose.runtime.*
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry

/** Keep paging stable when a watch checkpoint hides the current clip or a like changes its score. */
internal class HomeTimeline {
    var following by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set
    private var order = emptyList<String>()
    var currentId: String? = null

    fun reset(onlyFollowing: Boolean = following) {
        following = onlyFollowing
        currentId = null
        order = emptyList()
        generation++
    }

    fun resolve(loaded: List<MediaItem>, ranked: List<MediaItem>): List<VideoEntry> {
        val available = loaded.filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK ||
            (following && it.authorRelation != AuthorRelation.FOLLOW) }.associateBy { it.id }
        val candidates = if (following) loaded else ranked
        val ids = (order + candidates.map { it.id }).distinct().filter { it in available }
        return ids.map { available.getValue(it).toVideoEntry() }
    }

    fun rememberOrder(videos: List<VideoEntry>) { order = videos.map { it.id } }
}
