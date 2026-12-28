package com.tw.downloader.data.repository

import com.tw.downloader.data.model.LocalMediaItem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class VideoDeletionTest {
    private fun entry(uri: String) = LocalMediaItem("same-id", uri, "movie.mp4", "movie", 10, 20)
    private val targets = listOf(entry("one"), entry("two"), entry("three"), entry("two"))

    @Test fun approvalRetriesOnlyRequestedUriThenContinues() = runTest {
        val calls = mutableListOf<String>()
        val result = deleteVideos(targets, { item ->
            calls += item.uri
            if (calls.size == 2) DeleteOutcome.NeedPermission(item.uri) else DeleteOutcome.Success
        }, { uri -> uri == "two" })
        assertEquals(listOf("one", "two", "two", "three"), calls)
        assertEquals(DeleteSummary(setOf("one", "two", "three"), 0, 0), result)
    }

    @Test fun denialStopsWithoutClaimingDeletion() = runTest {
        val calls = mutableListOf<String>()
        val result = deleteVideos(targets, { item ->
            calls += item.uri
            if (item.uri == "two") DeleteOutcome.NeedPermission(Unit) else DeleteOutcome.Success
        }, { false })
        assertEquals(listOf("one", "two"), calls)
        assertEquals(DeleteSummary(setOf("one"), 0, 2), result)
    }

    @Test fun repeatedPermissionRequestDoesNotLoopOrMarkFileAsDeleted() = runTest {
        var approvals = 0
        val result = deleteVideos(targets, { item ->
            if (item.uri == "one") DeleteOutcome.NeedPermission(Unit) else DeleteOutcome.Failed("gone")
        }, { approvals++; true })
        assertEquals(1, approvals)
        assertEquals(DeleteSummary(emptySet(), 3, 0), result)
    }
}
