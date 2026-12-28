package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FeedRefillTest {
    private val query = FeedQuery(FeedRange.DAILY, "", "", 30)
    private fun page(number: Int, size: Int = 10, hasNext: Boolean = true) = WaterfallPage(
        List(size) { MediaItem("$number-$it", "url", ignored = number == 1) }, number, size, hasNext,
    )

    @Test fun continuesThroughFilteredAndDuplicatePagesAndStopsAtTarget() = runTest {
        lateinit var pager: FeedPager
        val requests = mutableListOf<Int>()
        pager = FeedPager(this, fetch = { _, number ->
            requests += number
            if (number == 3) page(2) else page(number)
        }, visibleCount = { FeedFilters().applyTo(pager.items, "").size })
        pager.refresh(query)
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3, 4), requests)
        assertEquals(30, pager.items.size)
        assertTrue(pager.loadMoreError.isEmpty())
        pager.refill()
        advanceUntilIdle()
        assertEquals(4, requests.size)
    }

    @Test fun capStopsEveryAutoTriggerUntilExplicitContinuation() = runTest {
        val requests = mutableListOf<Int>()
        val pager = FeedPager(this, fetch = { _, number ->
            requests += number
            page(number, hasNext = number < 5)
        }, visibleCount = { 0 })
        pager.refresh(query)
        advanceUntilIdle()
        pager.more()
        pager.refill()
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 3, 4), requests)
        assertTrue(pager.loadMoreError.isNotBlank())
        pager.more(manual = true)
        advanceUntilIdle()
        assertEquals(5, requests.last())
        assertFalse(pager.hasNext)
    }

    @Test fun partialFailureKeepsSuccessfulPagesAndRetriesFailedCursor() = runTest {
        val requests = mutableListOf<Int>()
        val pager = FeedPager(this, fetch = { _, number ->
            requests += number
            if (requests.size == 2) error("offline")
            page(number, hasNext = number < 2)
        }, visibleCount = { 0 })
        pager.refresh(query)
        advanceUntilIdle()
        assertEquals("offline", pager.loadMoreError)
        assertEquals(10, pager.items.size)
        assertTrue(pager.loadError.isBlank())
        pager.more(manual = true)
        advanceUntilIdle()
        assertEquals(listOf(1, 2, 2), requests)
        assertEquals(20, pager.items.size)
    }

    @Test fun deduplicatesAcrossCanonicalIdAndAliasAndRefillsOnlyMissingSlots() = runTest {
        lateinit var pager: FeedPager
        var hidden = 0
        pager = FeedPager(this, fetch = { _, number ->
            if (number == 1) page(1, 20) else page(number, 2).let {
                it.copy(items = it.items + MediaItem("alias", "url", urlCd = "1-0"))
            }
        }, visibleCount = { pager.items.size - hidden })
        pager.refresh(query)
        advanceUntilIdle()
        hidden = 2
        pager.refill(filtersChanged = true)
        advanceUntilIdle()
        assertEquals(22, pager.items.size)
        assertFalse(pager.items.any { it.id == "alias" })
    }
}
