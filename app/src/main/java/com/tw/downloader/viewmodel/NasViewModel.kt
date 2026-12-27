package com.tw.downloader.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasEntry
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.NasSessions
import com.tw.downloader.data.nas.NasSmbPool
import com.tw.downloader.data.nas.NasStore
import com.tw.downloader.data.nas.NasThumbnails
import com.tw.downloader.data.nas.NasUrls
import com.tw.downloader.data.nas.isVideoFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NasViewModel(app: Application) : AndroidViewModel(app) {

    private val store = NasStore(app)
    private val sessionMutex = Mutex()
    private var session: com.tw.downloader.data.nas.NasSession? = null
    private var sessionConnectionId = ""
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

    var loadGeneration by mutableStateOf(0)
        private set

    val connection: NasConnection?
        get() = connections.firstOrNull { it.id == selectedConnectionId }

    val playableEntries: List<NasEntry>
        get() = entries.filter { !it.isDirectory && isVideoFileName(it.name) }

    fun thumbKey(entry: NasEntry): String {
        val conn = connection ?: return ""
        return "${conn.id}|${entry.path}"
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
        clearThumbs()
        loadCurrent()
    }

    fun enterDirectory(path: String) {
        currentPath = path.trim('/')
        loadCurrent()
    }

    fun goUp() {
        if (currentPath.isEmpty()) return
        currentPath = currentPath.substringBeforeLast('/', "")
        loadCurrent()
    }

    fun refresh() {
        thumbFailed.clear()
        loadCurrent()
    }

    fun loadCurrent() {
        val conn = connection
        if (conn == null) {
            loadJob?.cancel()
            loading = false
            entries = emptyList()
            error = ""
            return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            loading = true
            error = ""
            try {
                entries = listFromNas(conn, currentPath)
                loadGeneration++
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                entries = emptyList()
                error = friendlyError(e)
            } finally {
                loading = false
            }
        }
    }

    private suspend fun listFromNas(conn: NasConnection, path: String): List<NasEntry> =
        sessionMutex.withLock {
            withContext(Dispatchers.IO) {
                if (session == null || sessionConnectionId != conn.id) {
                    runCatching { session?.close() }
                    session = NasSessions.open(conn)
                    sessionConnectionId = conn.id
                }
                val active = session!!
                try {
                    active.list(path)
                } catch (e: Exception) {
                    if (e is IllegalArgumentException) throw e
                    runCatching { session?.close() }
                    session = null
                    sessionConnectionId = ""
                    val recreated = NasSessions.open(conn)
                    session = recreated
                    sessionConnectionId = conn.id
                    recreated.list(path)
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
        NasSmbPool.close(conn.id)

        if (!existed) {
            selectedConnectionId = conn.id
            store.saveSelectedId(conn.id)
        }
        if (selectedConnectionId == conn.id) {
            currentPath = ""
            entries = emptyList()
            error = ""
            resetSession()
            clearThumbs()
            loadCurrent()
        }
    }

    fun deleteConnection(id: String) {
        connections = connections.filterNot { it.id == id }
        store.saveConnections(connections)
        NasSmbPool.close(id)
        if (selectedConnectionId == id) {
            selectedConnectionId = connections.firstOrNull()?.id.orEmpty()
            store.saveSelectedId(selectedConnectionId)
            currentPath = ""
            entries = emptyList()
            error = ""
            resetSession()
            clearThumbs()
            if (selectedConnectionId.isNotEmpty()) loadCurrent()
        }
    }

    fun ensureThumb(entry: NasEntry) {
        if (entry.isDirectory) return
        val conn = connection ?: return
        val key = "${conn.id}|${entry.path}"
        if (key in thumbPaths || key in thumbFailed || key in thumbJobs) return
        thumbJobs[key] = viewModelScope.launch {
            val meta = NasThumbnails.load(getApplication(), conn, entry)
            if (meta != null) {
                if (meta.posterPath != null) thumbPaths = thumbPaths + (key to meta.posterPath)
                if (meta.durationMs > 0) durationsMs = durationsMs + (key to meta.durationMs)
                if (meta.posterPath == null && meta.durationMs <= 0) thumbFailed += key
            } else {
                thumbFailed += key
            }
            thumbJobs.remove(key)
        }
    }

    /**
     * Builds the full-screen short-video playlist for all playable files in the current directory.
     */
    fun buildVideoEntries(): List<VideoEntry> {
        val conn = connection ?: return emptyList()
        return playableEntries.map { entry ->
            val key = "${conn.id}|${entry.path}"
            VideoEntry(
                id = "nas:${conn.id}:${entry.path}",
                src = when (conn.protocol) {
                    NasProtocol.WEBDAV -> NasUrls.webdavFileUrl(conn, entry.path)
                    NasProtocol.SMB -> NasUrls.smbUri(conn, entry.path)
                },
                poster = thumbPaths[key].orEmpty(),
                title = entry.name,
                durationSec = durationsMs[key]?.let { (it / 1000L).coerceAtLeast(1L) },
                isLocal = false,
                isNas = true,
            )
        }
    }

    private fun resetSession() {
        runCatching { session?.close() }
        session = null
        sessionConnectionId = ""
    }

    private fun clearThumbs() {
        thumbJobs.values.forEach { it.cancel() }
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
        thumbJobs.values.forEach { it.cancel() }
        runCatching { session?.close() }
        super.onCleared()
    }
}
