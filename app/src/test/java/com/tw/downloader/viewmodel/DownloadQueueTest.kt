package com.tw.downloader.viewmodel

import com.tw.downloader.data.download.MultiThreadDownloader.DownloadProgress
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.download.DownloadTask
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadQueueTest {
    private fun item(id: String) = MediaItem(id, "https://media.invalid/$id.mp4")
    private var disk = "[]"
    private val removed = mutableListOf<String>()
    private var starts = 0
    private fun TestScope.queue(transfer: suspend (DownloadTask, suspend (DownloadProgress) -> Unit) -> Unit) =
        DownloadQueue(this, { Json.decodeFromString(disk) }, { disk = Json.encodeToString(it) }, transfer,
            { removed += it.id }, { starts++ })

    @Test fun enqueueReportsOnlyNewAndResumedTasksAfterPersistence() = runTest {
        val queue = queue { _, _ -> error("not attached") }
        val paused = item("paused").copy(urlCd = "shared")
        val live = item("live")
        queue.enqueue(listOf(live, paused), "original").join()
        queue.pause(paused.id).join()
        val counts = mutableListOf<Int>()
        val batch = listOf(live, item("alias").copy(urlCd = "shared"), paused, item("new"), item("done").copy(downloaded = true))
        queue.enqueue(batch, "batch") { count ->
            assertEquals(queue.tasks, Json.decodeFromString<List<DownloadTask>>(disk))
            counts += count
        }.join()
        queue.enqueue(batch, "batch") { counts += it }.join()
        assertEquals(listOf(2, 0), counts)
        assertEquals(listOf("live", "paused", "new"), queue.tasks.map { it.id })
        assertEquals(listOf("original", "original", "batch"), queue.tasks.map { it.folder })
        assertTrue(queue.tasks.all { it.queued })
    }

    @Test fun batchMemberCancellationAndPauseLeaveSiblingIntact() = runTest {
        val single = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val queue = queue { task, emit ->
            started += task.id
            emit(DownloadProgress(47, 10, 47, 100))
            if (task.id == "single") single.await() else awaitCancellation()
        }
        queue.enqueue(listOf(item("single")), "")
        queue.enqueue(listOf(item("single"), item("a"), item("b")), "")
        runCurrent()
        assertTrue(started.isEmpty()) // durable before the service attaches
        queue.serviceState(true, true)
        runCurrent()
        assertEquals(listOf("single", "a"), started)
        assertEquals(0, queue["b"]?.percent)
        queue.pause("b")
        queue.cancel("a")
        runCurrent()
        assertEquals(listOf("a"), removed)
        assertNull(queue["a"])
        assertNull(queue["b"])
        assertEquals(47, queue["single"]?.percent)
        single.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, queue.completed)
        assertTrue(queue.tasks.single().paused)
    }

    @Test fun deduplicatesAndCountsPerItemFailuresWithoutCancellingSiblings() = runTest {
        var active = 0
        var maxActive = 0
        val saved = mutableListOf<String>()
        val queue = queue { task, _ ->
            active++
            maxActive = maxOf(maxActive, active)
            delay(50)
            active--
            if (task.id == "bad") error("failed")
            saved += task.id
        }
        queue.serviceState(true, true)
        queue.enqueue(listOf(item("1"), item("1"), item("bad"), item("2"), item("3").copy(downloaded = true)), "")
        advanceUntilIdle()
        assertEquals(2, maxActive)
        assertEquals(listOf("1", "2"), saved)
        assertEquals(2, queue.completed)
        assertEquals("failed", queue.tasks.single().failure)
        assertFalse(queue.busy)
    }

    @Test fun cancellationBeforeDispatchReleasesReservationForRetry() = runTest {
        val queue = queue { _, _ -> awaitCancellation() }
        val candidate = listOf(item("a"))
        queue.enqueue(candidate, "")
        queue.cancel("a")
        runCurrent()
        assertNull(queue["a"])
        queue.serviceState(true, true)
        queue.enqueue(candidate, "")
        runCurrent()
        assertTrue(queue.running("a"))
        queue.cancel("a")
        advanceUntilIdle()
        assertNull(queue["a"])
        assertEquals(2, removed.size)
    }

    @Test fun restartPreservesPauseDestinationPriorityAndToken() = runTest {
        val old = queue { _, _ -> awaitCancellation() }
        old.enqueue(listOf(item("a"), item("b"), item("c")), "tree")
        old.pause("b")
        old.prioritize("c")
        advanceUntilIdle()
        val tasks = old.tasks
        val started = mutableListOf<String>()
        val restored = queue { task, _ -> started += task.id }
        restored.restore()
        runCurrent()
        assertEquals(tasks, restored.tasks)
        assertTrue(starts > 0)
        restored.configure(1, 0)
        restored.serviceState(true, true)
        advanceUntilIdle()
        assertEquals(listOf("c", "a"), started)
        assertEquals("tree", restored.tasks.single().folder)
        restored.resume()
        advanceUntilIdle()
        assertEquals(listOf("c", "a", "b"), started)
        assertEquals("[]", disk)
    }

    @Test fun networkLossAndRapidPauseResumeNeverOverlapWriters() = runTest {
        var active = 0
        var runs = 0
        val queue = queue { _, _ ->
            assertEquals(0, active++)
            try {
                if (++runs <= 2) awaitCancellation()
            } finally {
                withContext(NonCancellable) { delay(100); active-- }
            }
        }
        queue.serviceState(true, true)
        queue.enqueue(listOf(item("x")), "")
        runCurrent()
        queue.serviceState(true, false)
        advanceUntilIdle()
        assertEquals(1, runs)
        queue.serviceState(true, true)
        runCurrent()
        queue.pause("x")
        queue.resume("x")
        advanceUntilIdle()
        assertEquals(3, runs)
        assertEquals(1, queue.completed)
    }

    @Test fun networkRetryIsBoundedAndManualRetryWorks() = runTest {
        var attempts = 0
        val queue = queue { _, _ -> if (++attempts < 4) throw IOException("offline") }
        queue.serviceState(true, true)
        queue.enqueue(listOf(item("retry")), "")
        advanceUntilIdle()
        assertEquals(3, attempts)
        assertTrue(queue.tasks.single().failure.isNotEmpty())
        queue.retryFailed()
        advanceUntilIdle()
        assertEquals(4, attempts)
        assertEquals(1, queue.completed)
    }

    @Test fun aliasReservationAndFailedWriteDoNotStartDuplicateWorkers() = runTest {
        val starts = mutableListOf<String>()
        val queue = queue { task, _ -> starts += task.id }
        queue.serviceState(true, true)
        queue.enqueue(listOf(item("id").copy(urlCd = "alias"), item("alias"), item("other").copy(urlCd = "alias")), "")
        advanceUntilIdle()
        assertEquals(listOf("id"), starts)
        val blocked = DownloadQueue(this, { emptyList() }, { throw IOException("full") },
            { _, _ -> fail("unpersisted task started") }, {}, { fail("service started") })
        blocked.enqueue(listOf(item("new")), "") { fail("unpersisted batch reported success") }
        advanceUntilIdle()
        assertTrue(blocked.tasks.isEmpty())
        assertTrue(blocked.error.isNotBlank())
    }

    @Test fun privateDownloadsStayOutsideProfileAfterRestartAndResume() = runTest {
        val queue = queue { _, _ -> error("not attached") }
        queue.enqueue(listOf(item("private")), "", learn = false)
        queue.enqueue(listOf(item("normal")), "", learn = true)
        queue.pause()
        advanceUntilIdle()
        val learned = mutableListOf<String>()
        val restored = queue { task, _ -> if (task.learn) learned += task.id }
        restored.restore()
        restored.resume()
        restored.serviceState(true, true)
        advanceUntilIdle()
        assertEquals(listOf("normal"), learned)
        assertEquals(2, restored.completed)
    }
}
