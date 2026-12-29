package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry

/** Each launch has exactly one source. In particular, a saved playlist must never extend into the feed. */
internal sealed class PlaybackQueue(val start: Int, val shuffled: Boolean = false) {
    class Local(val uris: List<String>, start: Int) : PlaybackQueue(start)
    class Nas(items: List<VideoEntry>, val connectionId: String, start: Int, shuffle: Boolean = false) :
        PlaybackQueue(if (shuffle) 0 else start, shuffle) {
        // Shuffle once, then use ordered playback. No random replacement on each transition.
        val videos = if (shuffle) items.distinctBy { it.likeKey }.shuffled() else items
    }
    class Saved(val videos: List<VideoEntry>, start: Int, shuffled: Boolean = false) : PlaybackQueue(start, shuffled)
    class Discovery(val videos: List<VideoEntry>, start: Int) : PlaybackQueue(start) {
        fun extend(candidates: List<VideoEntry>): Discovery {
            val known = videos.mapTo(HashSet()) { it.likeKey }
            val extra = candidates.filter { known.add(it.likeKey) }
            return if (extra.isEmpty()) this else Discovery(videos + extra, start)
        }
    }
    class Feed(val ids: List<String>, start: Int) : PlaybackQueue(start) {
        // Sorting a new page by duration or popularity must not move the video under the user's finger.
        fun extend(visible: List<MediaItem>): Feed {
            val known = ids.toHashSet()
            val extra = visible.mapNotNull { if (known.add(it.id)) it.id else null }
            return if (extra.isEmpty()) this else Feed(ids + extra, start)
        }

        fun resolve(items: List<MediaItem>): List<VideoEntry> {
            val current = items.associateBy { it.id }
            return ids.mapNotNull { current[it]?.toVideoEntry() }
        }
    }
}
