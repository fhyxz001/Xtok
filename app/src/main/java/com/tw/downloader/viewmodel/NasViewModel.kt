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
import com.tw.downloader.data.nas.video
import com.tw.downloader.data.nas.offlineFile
import com.tw.downloader.data.nas.cacheKey
import com.tw.downloader.data.nas.isVideoFileName
import com.tw.downloader.data.nas.sourceKey
import com.tw.downloader.data.nas.validNasPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NasViewModel(app: Application) : AndroidViewModel(app) {

    internal val media = NasLibrary(app as com.tw.downloader.TwApp, viewModelScope)
    private val store = NasStore(app)
    private val history = (app as com.tw.downloader.TwApp).playbackStore.history
    private val recentFolders = mutableMapOf<String, List<String>>()
    var pins by mutableStateOf(emptySet<String>())
        private set
    var recent by mutableStateOf(emptyList<String>())
        private set

    private fun restoreFolders() {
        val source = connection?.sourceKey()
        pins = source?.let(store::pinnedFolders).orEmpty()
        recent = if (source == null || history.incognito) emptyList() else recentFolders[source].orEmpty()
        currentPath = when {
            source == null || history.incognito -> ""
            history.persistent -> store.lastFolder(source)
            else -> recent.firstOrNull().orEmpty()
        }
    }

    private fun rememberFolder(source: String, path: String) {
        if (history.incognito || !validNasPath(path)) return
        recent = (listOf(path) + recentFolders[source].orEmpty()).distinct().take(6)
        recentFolders[source] = recent
        if (history.persistent) store.saveLastFolder(source, path)
    }

    internal fun clearFolderHistory() {
        store.forgetLastFolders()
        recentFolders.clear()
        recent = emptyList()
    }

    fun togglePin(path: String) {
        val source = connection?.sourceKey() ?: return
        if (path.isEmpty() || !validNasPath(path)) return
        pins = if (path in pins) pins - path else pins + path
        store.savePins(source, pins)
    }

    private var session: NasSession? = null
    private var loadJob: Job? = null
    private var loadedOnce = false

    private val thumbJobs = mutableMapOf<String, Job>()
    private val thumbFailed = mutableSetOf<String>()

    var connections by mutableStateOf(emptyList<NasConnection>())
        private set
    var selectedConnectionId by mutableStateOf("")
        private set
    var readingConfig by mutableStateOf(false)
        private set
    var configError by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var saveError by mutableStateOf("")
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

    private val sources by androidx.compose.runtime.derivedStateOf { connections.associateBy { it.sourceKey() } }

    internal fun canPlay(video: VideoEntry): Boolean {
        if (!video.isNas) return true
        val source = sources[video.nasSourceKey] ?: return false
        return !source.needsPassword || media.cached(video)
    }

    val playableEntries: List<NasEntry>
        get() = entries.filter { !it.isDirectory && isVideoFileName(it.name) }

    fun thumbKey(entry: NasEntry): String {
        val conn = connection ?: return ""
        return entry.cacheKey(conn)
    }

    init { loadConnections() }

    fun loadConnections() {
        if (readingConfig) return
        readingConfig = true
        configError = false
        viewModelScope.launch {
            try {
                connections = withContext(Dispatchers.IO) { store.loadConnections() }
                selectedConnectionId = store.loadSelectedId().takeIf { id -> connections.any { it.id == id } }
                    ?: connections.firstOrNull()?.id.orEmpty()
                restoreFolders()
                if (loadedOnce && selectedConnectionId.isNotEmpty()) loadCurrent()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                configError = true
            } finally {
                readingConfig = false
            }
        }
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
        restoreFolders()
        entries = emptyList()
        error = ""
        resetSession()
        invalidateThumbnails()
        loadCurrent()
    }

    fun enterDirectory(path: String) {
        val next = path.trim('/')
        if (currentPath == next || !validNasPath(next)) return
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
        if (error.isNotBlank()) resetSession()
        thumbFailed.clear()
        loadCurrent()
    }

    fun loadCurrent() {
        loadJob?.cancel()
        val conn = connection
        val path = currentPath
        val privateAtStart = history.incognito
        error = ""
        if (conn == null) {
            loading = false
            entries = emptyList()
            return
        }
        if (conn.needsPassword) {
            loading = false
            error = "请编辑此连接并重新输入密码"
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
                if (!privateAtStart) rememberFolder(conn.sourceKey(), path)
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

    fun resetSaveError() { saveError = "" }

    fun updateConnection(id: String, replacement: NasConnection?, onSaved: () -> Unit) {
        if (saving || readingConfig || configError) return
        val existed = connections.any { it.id == id }
        val next = when {
            replacement == null -> connections.filterNot { it.id == id }
            existed -> connections.map { if (it.id == id) replacement else it }
            else -> connections + replacement
        }
        saving = true
        saveError = ""
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.saveConnections(next, setOf(id)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveError = "无法安全保存连接，请解锁设备后重试。也可以关闭保存密码。"
                return@launch
            } finally {
                saving = false
            }
            val old = connections.find { it.id == id }
            if (old != null && old.sourceKey() != replacement?.sourceKey()) {
                store.forgetFolders(old.sourceKey())
                recentFolders.remove(old.sourceKey())
                if (media.archive.target?.source == old.sourceKey()) media.archive.configure(null)
            }
            connections = next
            if (replacement?.protocol != NasProtocol.SMB) {
                viewModelScope.launch(Dispatchers.IO) { NasSmbPool.close(id) }
            }
            if (!existed || selectedConnectionId == id) {
                selectedConnectionId = replacement?.id ?: next.firstOrNull()?.id.orEmpty()
                store.saveSelectedId(selectedConnectionId)
                restoreFolders()
                entries = emptyList()
                resetSession()
                invalidateThumbnails()
                loadCurrent()
            }
            onSaved()
        }
    }

    fun ensureThumb(entry: NasEntry) {
        if (entry.isDirectory) return
        val conn = connection ?: return
        val key = entry.cacheKey(conn)
        val offline = key in media[conn].offline
        if (conn.needsPassword && !offline) return
        if (key in thumbPaths || key in thumbFailed || key in thumbJobs) return
        thumbJobs[key] = viewModelScope.launch {
            try {
                val meta = NasThumbnails.load(getApplication(), conn, entry,
                    getApplication<Application>().offlineFile(key).takeIf { offline })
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
        return entry.video(conn, thumbPaths[key].orEmpty(), durationsMs[key])
    }

    private fun resetSession() {
        loadJob?.cancel()
        runCatching { session?.close() }
        session = null
    }

    fun invalidateThumbnails() {
        loadGeneration++
        thumbJobs.values.toList().forEach { it.cancel() }
        thumbJobs.clear()
        thumbFailed.clear()
        thumbPaths = emptyMap()
        durationsMs = emptyMap()
    }

    private fun friendlyError(e: Exception): String {
        val message = e.message.orEmpty()
        return when {
            message.contains("认证") || message.contains("LOGON_FAILURE") -> "认证失败，请检查用户名和密码"
            e is SocketTimeoutException || message.contains("timeout", ignoreCase = true) -> "连接超时，请检查主机和端口"
            e is UnknownHostException -> "找不到主机，请检查 NAS 地址"
            e is ConnectException -> "无法连接，请检查 NAS 地址和端口"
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
