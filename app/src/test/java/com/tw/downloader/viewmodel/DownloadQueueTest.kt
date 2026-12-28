package com.tw.downloader.viewmodel

import com.tw.downloader.data.download.MultiThreadDownloader.DownloadProgress
import com.tw.downloader.data.model.MediaItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadQueueTest {
    private fun item(id: String) = MediaItem(id, "https://media.invalid/$id.mp4")
    private val ignoreProgress: (Int, Int, Int) -> Unit = { _, _, _ -> }

    @Test fun batchCancellationLeavesSingleIntactAndReleasesQueuedItems() = runTest {
        val single = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val saved = mutableListOf<String>()
        val queue = DownloadQueue(this, { video, emit ->
            started += video.id
            emit(DownloadProgress(47, 10, 47, 100))
            if (video.id == "single") single.await() else awaitCancellation()
        }) { saved += it.id }
        queue.start(listOf(item("single")), false, ignoreProgress) {}
        var result: DownloadQueue.Summary? = null
        queue.start(listOf(item("single"), item("a"), item("b")), true, ignoreProgress) { result = it }
        runCurrent()
        assertEquals(listOf("single", "a"), started)
        assertEquals(0, queue["b"]?.percent)
        assertTrue(queue.isBatchItem("a"))
        assertTrue(queue.isBatchItem("b"))
        assertFalse(queue.isBatchItem("single"))
        assertFalse(queue.start(listOf(item("a")), false, ignoreProgress) {})
        queue.cancelBatch()
        runCurrent()
        assertTrue(checkNotNull(result).cancelled)
        assertFalse(queue.batchRunning)
        assertNull(queue["a"])
        assertNull(queue["b"])
        assertFalse(queue.isBatchItem("b"))
        assertEquals(47, queue["single"]?.percent)
        single.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("single"), saved)
        assertNull(queue["single"])
    }

    @Test fun deduplicatesAndCountsPerItemFailuresWithoutCancellingSiblings() = runTest {
        var active = 0
        var maxActive = 0
        val saved = mutableListOf<String>()
        val queue = DownloadQueue(this, { video, _ ->
            active++
            maxActive = maxOf(maxActive, active)
            delay(50)
            active--
            if (video.id == "bad") error("failed")
        }) { saved += it.id }
        var result: DownloadQueue.Summary? = null
        queue.start(listOf(item("1"), item("1"), item("bad"), item("2"), item("3").copy(downloaded = true)),
            true, ignoreProgress) { result = it }
        advanceUntilIdle()
        assertEquals(2, maxActive)
        assertEquals(listOf("1", "2"), saved)
        assertEquals(DownloadQueue.Summary(2, mapOf("bad" to "failed"), false), result)
        assertFalse(queue.batchRunning)
    }

    @Test fun cancellationBeforeDispatchReleasesReservationForRetry() = runTest {
        val queue = DownloadQueue(this, { _, _ -> awaitCancellation() }) {}
        val candidate = listOf(item("a"))
        assertTrue(queue.start(candidate, false, ignoreProgress) {})
        assertTrue(queue.cancelSingle("a"))
        advanceUntilIdle()
        assertNull(queue["a"])
        assertTrue(queue.start(candidate, false, ignoreProgress) {})
        runCurrent()
        queue.cancelSingle("a")
        advanceUntilIdle()
        assertNull(queue["a"])
    }
}
