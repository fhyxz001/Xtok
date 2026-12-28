package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.*
import org.junit.Assert.*
import org.junit.Test

class FeedFiltersTest {
    private val clip = MediaItem("v1", "test", title = "Forest", tweetAccount = "Alice", duration = 32)
    private val catalog = listOf(
        clip,
        clip.copy(id = "v2", duration = 9, downloaded = true),
        clip.copy(id = "v3", tweetAccount = "Bob", authorRelation = AuthorRelation.BLOCK),
        clip.copy(id = "v4", ignored = true),
        clip.copy(id = "v5", duration = null, tweetAccount = "@ALICE", authorRelation = AuthorRelation.FOLLOW),
    )

    @Test fun atSearchMatchesHandlesOnlyAndIgnoresCaseAndSpaces() {
        assertTrue(matchesSearch(" @alI ", "Alice", "test"))
        assertTrue(matchesSearch("@AL", "@Alice", "test"))
        assertFalse(matchesSearch("@ali", "Bob", "@Alice"))
        assertTrue(matchesSearch(" id ", "", "test", "MyID"))
        assertEquals(listOf("v1", "v2", "v5"), FeedFilters().applyTo(catalog, "@Alice").map { it.id })
    }

    @Test fun hiddenAndDurationFiltersAreAppliedBeforeSorting() {
        val filters = FeedFilters(sort = WaterfallSort.DURATION_ASC)
        assertEquals(listOf("v2", "v1", "v5"), filters.applyTo(catalog, "FoREST").map { it.id })
        assertEquals(listOf(clip), filters.copy(minDuration = 10).applyTo(catalog, ""))
        assertEquals(5, filters.copy(showHidden = true).applyTo(catalog, "").size)
        assertEquals(listOf("v5"), filters.copy(onlyFollowed = true, author = "Alice").applyTo(catalog, "").map { it.id })
        assertEquals(listOf("v1", "v5"), filters.copy(onlyUndownloaded = true).applyTo(catalog, "").map { it.id })
    }

    @Test fun localFiltersDoNotResetTheServerCursor() {
        val base = FeedFilters()
        val localChanges = base.copy(onlyFollowed = true, author = "Alice", minDuration = 30, sort = WaterfallSort.NEWEST)
        val query = base.query(FeedRange.WEEKLY, 30)
        assertEquals(query, localChanges.query(FeedRange.WEEKLY, 30))
        assertNotEquals(query, localChanges.copy(sort = WaterfallSort.PV).query(FeedRange.WEEKLY, 30))
        assertNotEquals(query, localChanges.copy(category = "anime").query(FeedRange.WEEKLY, 30))
    }
}
