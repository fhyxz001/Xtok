package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.FeedRange
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.WaterfallPage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FeedPagerTest {
    private val query = FeedQuery(FeedRange.DAILY, "", "favorite", 30)
    private fun page(number: Int, vararg ids: String) = WaterfallPage(
        ids.map { MediaItem(it, "https://media.invalid/$it") }, number, 30, hasNext = true,
    )

    @Test fun cancelledOldRequestCannotOverwriteNewSortOrLoadingFlag() = runTest {
        val pager = FeedPager(this, fetch = { request, number ->
            if (request == query) withContext(NonCancellable) { delay(100) }
            else delay(200)
            page(number, request.sort)
        })
        pager.refresh(query)
        runCurrent()
        pager.refresh(query.copy(sort = "pv"))
        delay(150)
        assertTrue(pager.loading)
        assertTrue(pager.items.isEmpty())
        advanceUntilIdle()
        assertEquals("pv", pager.items.single().id)
        assertFalse(pager.loading)
    }

    @Test fun duplicatePagePausesAutoFetchButDoesNotLoseNextPage() = runTest {
        val requests = mutableListOf<Int>()
        val pager = FeedPager(this, fetch = { _, number ->
            requests += number
            if (number == 3) page(number, "a", "b", "b") else page(number, "a")
        })
        pager.refresh(query)
        advanceUntilIdle()
        pager.more()
        pager.more()
        advanceUntilIdle()
        assertTrue(pager.hasNext)
        assertTrue(pager.loadMoreError.isNotEmpty())
        pager.more()
        advanceUntilIdle()
        assertEquals(listOf(1, 2), requests)
        pager.more(manual = true)
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), pager.items.map { it.id })
    }

    @Test fun failedRefreshPreservesOnlyMatchingQueryAndRetryUsesSamePage() = runTest {
        var offline = false
        val errors = mutableListOf<String>()
        val pager = FeedPager(this, fetch = { _, number ->
            if (offline) error("offline")
            page(number, number.toString())
        }, onRefreshFailed = { errors += it })
        pager.refresh(query)
        advanceUntilIdle()
        offline = true
        pager.refresh(query)
        advanceUntilIdle()
        assertEquals(listOf("offline"), errors)
        assertEquals("1", pager.items.single().id)
        pager.more()
        advanceUntilIdle()
        assertEquals("offline", pager.loadMoreError)
        offline = false
        pager.more(manual = true)
        advanceUntilIdle()
        assertEquals(listOf("1", "2"), pager.items.map { it.id })
        offline = true
        pager.refresh(query.copy(range = FeedRange.ALL))
        advanceUntilIdle()
        assertTrue(pager.items.isEmpty())
        assertFalse(pager.hasNext)
        assertEquals("offline", pager.loadError)
    }
}
