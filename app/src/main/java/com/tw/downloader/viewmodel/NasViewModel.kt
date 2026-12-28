package com.tw.downloader.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasEntry
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.NasSession
import com.tw.downloader.data.nas.NasSessions
import com.tw.downloader.data.nas.NasSmbPool
import com.tw.downloader.data.nas.NasStore
import com.tw.downloader.data.nas.NasThumbnails
import com.tw.downloader.data.nas.NasUrls
import com.tw.downloader.data.nas.cacheKey
import com.tw.downloader.data.nas.isVideoFileName
import com.tw.downloader.data.nas.sourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NasViewModel(app: Application) : AndroidViewModel(app) {

    private val store = NasStore(app)
    private var session: NasSession? = null
    private var loadJob: Job? = null
    private var loadedOnce = false

    private val thumbJobs = mutableMapOf<String, Job>()
    private val thumbFailed = mutableSetOf<String>()

    var connections by mutableStateOf(store.loadConnections())
        private set

    var selectedConnectionId by mutableStateOf(
        store.loadSelectedId().takeIf { id -> connections.any { it.id == id } }
            ?: connections.firstOrNull()?.id.orEmpty(),
    )
        private set

    var currentPath by mutableStateOf("")
        private set

    var entries by mutableStateOf<List<NasEntry>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf("")
        private set

    var thumbPaths by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    var durationsMs by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    var loadGeneration by mutableIntStateOf(0)
        private set

    val connection: NasConnection?
        get() = connections.firstOrNull { it.id == selectedConnectionId }

    val playableEntries: List<NasEntry>
        get() = entries.filter { !it.isDirectory && isVideoFileName(it.name) }

    fun thumbKey(entry: NasEntry): String {
        val conn = connection ?: return ""
        return entry.cacheKey(conn)
    }

    fun ensureLoaded() {
        if (loadedOnce) return
        loadedOnce = true
        if (selectedConnectionId.isNotEmpty()) loadCurrent()
    }

    fun selectConnection(id: String) {
        if (id == selectedConnectionId && entries.isNotEmpty()) return
        selectedConnectionId = id
        store.saveSelectedId(id)
        currentPath = ""
        entries = emptyList()
        error = ""
        resetSession()
        invalidateThumbnails()
        loadCurrent()
    }

    fun enterDirectory(path: String) {
        val next = path.trim('/')
        if (currentPath == next) return
        currentPath = next
        entries = emptyList()
        invalidateThumbnails()
        loadCurrent()
    }

    fun goUp() {
        if (currentPath.isEmpty()) return
        enterDirectory(currentPath.substringBeforeLast('/', ""))
    }

    fun refresh() {
        thumbFailed.clear()
        loadCurrent()
    }

    fun loadCurrent() {
        loadJob?.cancel()
        val conn = connection
        val path = currentPath
        error = ""
        if (conn == null) {
            loading = false
            entries = emptyList()
            return
        }
        // Session ownership stays on Main. Each transport handles its own IO and reconnect policy.
        loadJob = viewModelScope.launch {
            loading = true
            try {
                val active = session ?: NasSessions.open(conn).also { session = it }
                val result = active.list(path)
                ensureActive()
                entries = result
                loadGeneration++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                entries = emptyList()
                error = friendlyError(failure)
            } finally {
                if (isActive) loading = false
            }
        }
    }

    fun saveConnection(conn: NasConnection) {
        val existed = connections.any { it.id == conn.id }
        connections = if (existed) {
            connections.map { if (it.id == conn.id) conn else it }
        } else {
            connections + conn
        }
        store.saveConnections(connections)
        // SMB compares connection settings on next use. Do not close a newly opened session asynchronously.
        if (existed && conn.protocol != NasProtocol.SMB) {
            viewModelScope.launch(Dispatchers.IO) { NasSmbPool.close(conn.id) }
        }

        if (!existed) {
            selectedConnectionId = conn.id
            store.saveSelectedId(conn.id)
        }
        if (selectedConnectionId == conn.id) {
            currentPath = ""
            entries = emptyList()
            error = ""
            resetSession()
            invalidateThumbnails()
            loadCurrent()
        }
    }

    fun deleteConnection(id: String) {
        connections = connections.filterNot { it.id == id }
        store.saveConnections(connections)
        viewModelScope.launch(Dispatchers.IO) { NasSmbPool.close(id) }
        if (selectedConnectionId == id) {
            selectedConnectionId = connections.firstOrNull()?.id.orEmpty()
            store.saveSelectedId(selectedConnectionId)
            currentPath = ""
            entries = emptyList()
            error = ""
            resetSession()
            invalidateThumbnails()
            loadCurrent()
        }
    }

    fun ensureThumb(entry: NasEntry) {
        if (entry.isDirectory) return
        val conn = connection ?: return
        val key = entry.cacheKey(conn)
        if (key in thumbPaths || key in thumbFailed || key in thumbJobs) return
        thumbJobs[key] = viewModelScope.launch {
            try {
                val meta = NasThumbnails.load(getApplication(), conn, entry)
                ensureActive()
                if (meta?.posterPath != null) thumbPaths = thumbPaths + (key to meta.posterPath)
                if (meta != null && meta.durationMs > 0) durationsMs = durationsMs + (key to meta.durationMs)
                if (meta?.posterPath == null) thumbFailed += key
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                thumbFailed += key
            } finally {
                if (thumbJobs[key] === coroutineContext[Job]) thumbJobs.remove(key)
            }
        }
    }

    fun videoEntry(entry: NasEntry): VideoEntry? {
        val conn = connection ?: return null
        val key = entry.cacheKey(conn)
        return VideoEntry(
            id = "nas:$key",
            src = when (conn.protocol) {
                NasProtocol.WEBDAV -> NasUrls.webdavFileUrl(conn, entry.path)
                NasProtocol.SMB -> NasUrls.smbUri(conn, entry.path)
            },
            poster = thumbPaths[key].orEmpty(),
            title = entry.name,
            durationSec = durationsMs[key]?.let { (it / 1000L).coerceAtLeast(1L) },
            isNas = true,
            nasSourceKey = conn.sourceKey(),
        )
    }

    private fun resetSession() {
        loadJob?.cancel()
        runCatching { session?.close() }
        session = null
    }

    fun invalidateThumbnails() {
        thumbJobs.values.toList().forEach { it.cancel() }
        thumbJobs.clear()
        thumbFailed.clear()
        thumbPaths = emptyMap()
        durationsMs = emptyMap()
    }

    private fun friendlyError(e: Exception): String {
        val message = e.message.orEmpty()
        return when {
            message.contains("认证", ignoreCase = true) -> message
            e is SocketTimeoutException || message.contains("timeout", ignoreCase = true) -> "连接超时，请检查主机和端口"
            e is UnknownHostException -> "找不到主机：${e.message.orEmpty()}"
            e is ConnectException -> "无法连接，请检查 NAS 地址和端口"
            message.isNotBlank() -> message.take(160)
            else -> "读取失败，请重试"
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        thumbJobs.values.toList().forEach { it.cancel() }
        runCatching { session?.close() }
        super.onCleared()
    }
}
