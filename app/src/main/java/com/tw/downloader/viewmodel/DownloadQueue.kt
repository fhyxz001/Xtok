package com.tw.downloader.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.download.MultiThreadDownloader.DownloadProgress
import com.tw.downloader.data.model.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** One owner per video, including queued and cancelling jobs. All bookkeeping runs on the UI scope. */
internal class DownloadQueue(
    private val scope: CoroutineScope,
    private val transfer: suspend (MediaItem, suspend (DownloadProgress) -> Unit) -> Unit,
    private val onSaved: (MediaItem) -> Unit,
) {
    data class Summary(val saved: Int, val failures: Map<String, String>, val cancelled: Boolean)

    private val uiContext = scope.coroutineContext.minusKey(Job)
    private val permits = Semaphore(2)
    private val progress = mutableStateMapOf<String, DownloadProgress>()
    private val singles = mutableMapOf<String, Job>()
    private var batch by mutableStateOf<Job?>(null)
    val batchRunning get() = batch != null
    operator fun get(id: String): DownloadProgress? = progress[id]

    fun isBatchItem(id: String) = id in progress && id !in singles

    fun cancelBatch() = batch?.cancel()

    fun cancelSingle(id: String): Boolean {
        val job = singles[id] ?: return false
        job.cancel()
        return true
    }

    fun start(
        candidates: List<MediaItem>,
        isBatch: Boolean,
        onProgress: (finished: Int, total: Int, percent: Int) -> Unit,
        onFinished: (Summary) -> Unit,
    ): Boolean {
        if (isBatch && batchRunning) return false
        if (!isBatch) require(candidates.size == 1)
        val targets = candidates.distinctBy { it.id }.filter {
            it.id.isNotBlank() && it.url.isNotBlank() && it.id !in progress && (!it.downloaded || it.deletedBefore)
        }
        if (targets.isEmpty()) return false
        val pending = targets.mapTo(mutableSetOf()) { it.id }
        pending.forEach { progress[it] = DownloadProgress(0, 0, 0, -1) }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val owner = checkNotNull(coroutineContext[Job])
            if (isBatch) batch = owner else singles[targets.single().id] = owner
            var saved = 0
            val failures = mutableMapOf<String, String>()
            var completed = false
            var lastReport = 0L
            try {
                onProgress(0, targets.size, 0)
                coroutineScope {
                    for (item in targets) launch {
                        permits.withPermit {
                            try {
                                transfer(item) { update ->
                                    withContext(uiContext) {
                                        progress[item.id] = update
                                        val now = System.nanoTime()
                                        if (now - lastReport >= 1_000_000_000L) {
                                            lastReport = now
                                            val finished = saved + failures.size
                                            val partial = pending.sumOf { progress[it]?.percent ?: 0 }
                                            onProgress(finished, targets.size, (finished * 100 + partial) / targets.size)
                                        }
                                    }
                                }
                                saved++
                                onSaved(item)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                failures[item.id] = error.message ?: "请检查网络或代理"
                            } finally {
                                pending.remove(item.id)
                                progress.remove(item.id)
                            }
                        }
                    }
                }
                completed = true
            } finally {
                // Only untouched entries still belong to this group; never clear a concurrent download.
                pending.forEach { progress.remove(it) }
                if (isBatch) batch = null else singles.remove(targets.single().id)
                onFinished(Summary(saved, failures, !completed))
            }
        }
        return true
    }
}
