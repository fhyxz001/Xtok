package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.PlayerPrefs
import com.tw.downloader.ui.screens.DragAction
import com.tw.downloader.ui.screens.dragAction
import org.junit.Assert.*
import org.junit.Test

class HomeTimelineTest {
    private fun item(id: String) = MediaItem(id, "https://example.invalid/$id.mp4")

    @Test fun watchingAndRerankingNeverMoveCurrentVideoAndNewPagesAppendOnce() {
        val timeline = HomeTimeline()
        val initial = listOf(item("b"), item("a"))
        timeline.rememberOrder(timeline.resolve(initial, initial))
        timeline.currentId = "a"
        val next = initial + item("c")
        val result = timeline.resolve(next, listOf(item("c"), item("b"), item("c")))
        assertEquals(listOf("b", "a", "c"), result.map { it.id })
        assertEquals(timeline.currentId, result[1].id)
        timeline.reset()
        assertNull(timeline.currentId)
        assertEquals(listOf("c"), timeline.resolve(next, listOf(item("c"))).map { it.id })
    }

    @Test fun updatesMetadataAndRemovesBlockedIgnoredOrMissingItems() {
        val timeline = HomeTimeline()
        val items = listOf("a", "b", "c", "d").map(::item)
        timeline.rememberOrder(timeline.resolve(items, items))
        val updated = listOf(items[0].copy(ignored = true), items[1].copy(authorRelation = AuthorRelation.BLOCK),
            items[2].copy(tweetAccount = "author"))
        assertEquals("author", timeline.resolve(updated, items).single().tweetAccount)
    }

    @Test fun discoveryShowsAllEightBoardsAndDailyIsNamedDaily() {
        assertEquals(listOf("推荐", "日榜", "周榜", "月榜", "总榜", "宝藏发掘", "飙升", "随机"),
            com.tw.downloader.data.model.FeedRange.entries.map { it.label })
        assertEquals("日榜", com.tw.downloader.data.model.FeedRange.DAILY.label)
    }

    @Test fun followedAuthorsRespectTheSameRankingAsOtherAuthors() {
        val timeline = HomeTimeline()
        val loaded = listOf(item("a"), item("b").copy(authorRelation = AuthorRelation.FOLLOW))
        assertEquals("a", timeline.resolve(loaded, loaded.take(1)).single().id)
        assertEquals(listOf("b", "a"), timeline.resolve(loaded, loaded.reversed()).map { it.id })
    }

    @Test fun homePagesVerticallyAndSeeksHorizontallyLikeEveryOtherPlayer() {
        val prefs = PlayerPrefs()
        for (x in listOf(.02f, .5f, .98f)) {
            assertEquals(DragAction.PAGE, dragAction(x, 4f, -100f, prefs, homeFeed = true))
            assertEquals(DragAction.SEEK, dragAction(x, -100f, 4f, prefs, homeFeed = true))
            assertEquals(DragAction.SEEK, dragAction(x, 100f, 4f, prefs, homeFeed = true))
            assertEquals(DragAction.SEEK, dragAction(x, 88f, 4f, prefs))
            assertEquals(DragAction.SEEK, dragAction(x, 88f, 4f, prefs.copy(seekGesture = false), homeFeed = true))
        }
        assertEquals(DragAction.VOLUME, dragAction(.92f, 0f, 80f, prefs))
    }
}
