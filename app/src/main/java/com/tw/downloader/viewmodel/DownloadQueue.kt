package com.tw.downloader.viewmodel

import androidx.compose.runtime.*
import com.tw.downloader.data.download.DownloadTask
import com.tw.downloader.data.download.MultiThreadDownloader.DownloadProgress
import com.tw.downloader.data.model.MediaItem
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Main-thread owner shared by the service and UI. Only durable queued tasks can acquire a worker.
 * Running is deliberately transient: a process restart replays those tasks, not paused/failed ones.
 */
internal class DownloadQueue(
    private val scope: CoroutineScope,
    private val load: suspend () -> List<DownloadTask>,
    private val persist: suspend (List<DownloadTask>) -> Unit,
    private val transfer: suspend (DownloadTask, suspend (DownloadProgress) -> Unit) -> Unit,
    private val discard: suspend (DownloadTask) -> Unit,
    private val wake: () -> Unit,
) {
    private val lock = Mutex()
    private val main = scope.coroutineContext.minusKey(Job)
    private val jobs = mutableStateMapOf<String, Job>()
    private val progress = mutableStateMapOf<String, DownloadProgress>()
    private var attached = false
    var online by mutableStateOf(false)
        private set
    var tasks by mutableStateOf(emptyList<DownloadTask>())
        private set
    var loaded by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var lastCompletedId by mutableStateOf<String?>(null)
        private set
    var completed by mutableIntStateOf(0)
        private set
    var concurrency by mutableIntStateOf(2)
        private set
    var retries by mutableIntStateOf(2)
        private set
    val pending get() = tasks.any { it.queued }
    val busy get() = jobs.isNotEmpty()
    val activeCount get() = jobs.size
    val speed get() = progress.values.sumOf { it.bytesPerSec }
    val percent get() = tasks.filter { it.queued }.map { info(it).percent }.average().takeIf { it.isFinite() }?.toInt() ?: 0
    fun running(id: String) = id in jobs
    fun info(task: DownloadTask) = progress[task.id] ?: DownloadProgress(
        if (task.total > 0) (task.bytes * 100.0 / task.total).toInt().coerceIn(0, 99) else 0,
        0, task.bytes, task.total,
    )
    fun taskFor(id: String, alias: String) = tasks.firstOrNull { task ->
        task.id == id || (task.item.urlCd.isNotBlank() && task.item.urlCd == id) ||
            (alias.isNotBlank() && (task.id == alias || task.item.urlCd == alias))
    }
    operator fun get(id: String) = tasks.firstOrNull { it.id == id && it.queued }?.let(::info)

    fun configure(limit: Int, attempts: Int) {
        concurrency = limit.coerceIn(1, 4)
        retries = attempts.coerceIn(0, 3)
        dispatch()
    }

    private fun edit(
        start: Boolean = false,
        onCommitted: () -> Unit = {},
        change: (List<DownloadTask>) -> List<DownloadTask>,
    ) = scope.launch {
        lock.withLock {
            try {
                if (!loaded) {
                    tasks = load()
                    loaded = true
                }
                val next = change(tasks)
                if (next != tasks) {
                    persist(next)
                    val old = tasks
                    tasks = next
                    val byToken = next.associateBy { it.token }
                    for (task in old) {
                        val updated = byToken[task.token]
                        if (updated?.queued != true) jobs[task.id]?.cancel()
                        if (updated == null && !running(task.id)) clean(task)
                    }
                }
                error = ""
                if (start && pending && !attached) wake()
                dispatch()
                onCommitted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "下载队列不可用，请检查存储或重新打开应用"
            }
        }
    }

    fun restore(start: Boolean = true) = edit(start) { it }

    fun enqueue(items: List<MediaItem>, folder: String, learn: Boolean = false, onEnqueued: (Int) -> Unit = {}): Job {
        var enqueued = 0
        return edit(start = true, onCommitted = { onEnqueued(enqueued) }) { old ->
            val next = old.toMutableList()
            val known = mutableMapOf<String, Int>()
            fun register(item: MediaItem, index: Int) {
                known.putIfAbsent(item.id, index)
                if (item.urlCd.isNotBlank()) known.putIfAbsent(item.urlCd, index)
            }
            old.forEachIndexed { index, task -> register(task.item, index) }
            for (item in items) {
                if (item.id.isBlank() || item.url.isBlank() || (item.downloaded && !item.deletedBefore)) continue
                val index = known[item.id] ?: known[item.urlCd]
                if (index == null) {
                    register(item, next.size)
                    next += DownloadTask(item, folder, learn = learn)
                    enqueued++
                } else {
                    register(item, index)
                    if (!next[index].queued) {
                        next[index] = next[index].copy(paused = false, failure = "")
                        enqueued++
                    }
                }
            }
            next
        }
    }

    fun pause(id: String? = null) = edit { list -> list.map {
        if (it.queued && (id == null || id == it.id)) it.snapshot().copy(paused = true) else it
    } }
    fun resume(id: String? = null, start: Boolean = true) = edit(start) { list -> list.map {
        if (id == it.id || (id == null && it.paused)) it.copy(paused = false, failure = "") else it
    } }
    fun retryFailed() = edit(start = true) { list -> list.map { it.copy(failure = "") } }
    fun cancel(id: String) = edit { list -> list.filterNot { it.id == id } }
    fun prioritize(id: String) = edit { list -> list.sortedByDescending { it.id == id } }
    private fun DownloadTask.snapshot() = info(this).let { copy(bytes = it.downloadedBytes, total = it.totalBytes) }

    fun serviceState(attached: Boolean, connected: Boolean) {
        this.attached = attached
        online = attached && connected
        if (!online) jobs.values.toList().forEach { it.cancel() } else dispatch()
    }

    private fun clean(task: DownloadTask) {
        scope.launch { runCatching { discard(task) } }
    }

    private fun dispatch() {
        if (!online || error.isNotEmpty()) return
        for (task in tasks) {
            if (jobs.size >= concurrency) return
            if (!task.queued || running(task.id)) continue
            // Keep the reservation until all range writers have actually stopped, even on rapid pause/resume.
            val job = scope.launch(start = CoroutineStart.LAZY) { runTask(task) }
            jobs[task.id] = job
            job.invokeOnCompletion {
                scope.launch {
                    jobs.remove(task.id)
                    progress.remove(task.id)
                    if (tasks.none { it.token == task.token }) clean(task)
                    dispatch()
                }
            }
            job.start()
        }
    }

    private suspend fun runTask(task: DownloadTask) {
        var failures = 0
        while (true) {
            try {
                transfer(task) { tick -> withContext(main) { progress[task.id] = tick } }
                lastCompletedId = task.id
                completed++
                edit { list -> list.filterNot { it.token == task.token } }.join()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is IOException && failures++ < retries) {
                    delay(1000L shl failures)
                    continue
                }
                val message = when (e) {
                    is SecurityException -> "没有保存权限，请重新授权目录"
                    is IOException -> "网络或文件读写失败，请检查网络和空间"
                    else -> e.message.orEmpty().take(100).ifBlank { "下载失败" }
                }
                edit { list -> list.map {
                    if (it.token == task.token && it.queued) it.snapshot().copy(failure = message) else it
                } }.join()
                return
            }
        }
    }
}
