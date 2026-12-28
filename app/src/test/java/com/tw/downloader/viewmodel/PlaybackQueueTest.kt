package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.MediaItem
import org.junit.Assert.*
import org.junit.Test

class PlaybackQueueTest {
    private fun video(id: String) = MediaItem(id, "video:$id")

    @Test fun newlySortedPagesNeverMoveAlreadyQueuedItems() {
        val initial = PlaybackQueue.Feed(listOf("b", "a"), start = 1)
        val pageTwo = initial.extend(listOf("c", "b", "d", "a").map(::video))
        val pageThree = pageTwo.extend(listOf("e", "d", "b", "a", "c", "e").map(::video))
        assertEquals(listOf("b", "a", "c", "d", "e"), pageThree.ids)
        assertEquals("a", pageThree.ids[pageThree.start])
        assertSame(pageThree, pageThree.extend(emptyList()))
    }

    @Test fun metadataIsLiveEvenWhenItemsAreFilteredOutOfDiscovery() {
        val feed = PlaybackQueue.Feed(listOf("a", "b"), start = 0)
        val updated = feed.extend(listOf(video("b"))).resolve(listOf(video("b"), video("a").copy(tweetAccount = "alice")))
        assertEquals(listOf("a", "b"), updated.map { it.id })
        assertEquals("alice", updated.first().tweetAccount)
    }
}
