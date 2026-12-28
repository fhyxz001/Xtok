package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry

/** Each launch has exactly one source. In particular, a saved playlist must never extend into the feed. */
internal sealed class PlaybackQueue(val start: Int) {
    class Local(val uris: List<String>, start: Int) : PlaybackQueue(start)
    class Nas(val videos: List<VideoEntry>, val connectionId: String, start: Int) : PlaybackQueue(start)
    class Saved(val videos: List<VideoEntry>, start: Int) : PlaybackQueue(start)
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
