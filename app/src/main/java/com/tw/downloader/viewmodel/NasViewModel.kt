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
import com.tw.downloader.data.nas.NasProfile
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.NasSession
import com.tw.downloader.data.nas.NasSessions
import com.tw.downloader.data.nas.NasSmbPool
import com.tw.downloader.data.nas.NasStore
import com.tw.downloader.data.nas.ServiceMove
import com.tw.downloader.data.nas.NasThumbnails
import com.tw.downloader.data.nas.adoptConnections
import com.tw.downloader.data.nas.connectionFailure
import com.tw.downloader.data.nas.moveLinked
import com.tw.downloader.data.nas.nasServiceAddress
import com.tw.downloader.data.nas.rebase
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

class NasViewModel(app: Application) : AndroidViewModel(app) {

    internal val media = NasLibrary(app as com.tw.downloader.TwApp, viewModelScope)
    private val store = NasStore(app)
    private val tw = app as com.tw.downloader.TwApp
    private val history = tw.playbackStore.history
    internal val setup by lazy { NasSetup(tw, viewModelScope, this) }
    private val saves = Mutex()
    /** The address and account that the linked connections share. */
    internal var profile by mutableStateOf(NasProfile())
        private set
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
                val saved = withContext(Dispatchers.IO) { store.loadConnections() to store.loadProfile() }
                connections = saved.first
                profile = saved.second ?: adopt(saved.first)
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

    /** First start with this version: group what is already there. The connections themselves are not rewritten. */
    private suspend fun adopt(connections: List<NasConnection>): NasProfile {
        val service = nasServiceAddress(tw.nasDownloads.address)
        val grouped = adoptConnections(connections, service?.host.orEmpty()).copy(address = service?.toString().orEmpty())
        if (grouped.host.isEmpty()) return grouped
        // Not being able to save this is no reason to hide the connections; it is worked out again next time.
        try { withContext(Dispatchers.IO) { store.saveConnections(connections, emptySet(), grouped) } }
        catch (e: CancellationException) { throw e } catch (_: Exception) { }
        return grouped
    }

    private suspend fun commit(next: List<NasConnection>, changed: Set<String>, shared: NasProfile, service: ServiceMove? = null) {
        check(!readingConfig && !configError)
        if (service == null) withContext(Dispatchers.IO) { store.saveConnections(next, changed, shared) }
        else tw.nasDownloads.complete(service) { values -> store.saveConnections(next, changed, shared, values) }
        connections = next
        profile = shared
    }

    internal suspend fun editProfile(change: (NasProfile) -> NasProfile) = saves.withLock {
        commit(connections, emptySet(), change(profile))
    }

    /** Saves a connection that was just tested from the shared address. */
    internal suspend fun adopt(connection: NasConnection, shared: Boolean) = saves.withLock {
        check(connection.host.equals(profile.host, ignoreCase = true))
        val exists = connections.any { it.id == connection.id }
        val next = if (exists) connections.map { if (it.id == connection.id) connection else it } else connections + connection
        commit(next, setOf(connection.id), profile.copy(linked = profile.linked + connection.id,
            shared = if (shared) profile.shared + connection.id else profile.shared - connection.id))
        if (selectedConnectionId.isEmpty()) selectFirst(connection.id) else if (selectedConnectionId == connection.id) reopen()
    }

    /**
     * The user confirmed that the NAS has a new address. Host and passwords are saved together, and because the
     * identity of each connection stays the same, history, offline copies, indexes and the archive target remain.
     */
    internal suspend fun moveTo(request: MoveRequest, service: ServiceMove?, newDevice: Boolean = false) = saves.withLock {
        check(request.version == tw.nasDownloads.connectionVersion && request.host == profile.host)
        check(request.service == (service != null) && request.origins == request.destinations(connections, profile))
        val host = request.to.host
        val address = request.to.toString()
        if (newDevice) {
            check(service?.next == null)
            commit(connections, emptySet(), NasProfile(host = host, address = address), service)
            return@withLock
        }
        check(service == null || service.next?.base == request.to)
        val moved = connections.filter { it.id in profile.linked && it.host != host }.map { it.id }.toSet()
        commit(connections.moveLinked(profile, host), moved, profile.copy(host = host, address = address), service)
        viewModelScope.launch(Dispatchers.IO) { moved.forEach(NasSmbPool::close) }
        if (selectedConnectionId in moved) reopen()
    }

    private fun selectFirst(id: String) {
        selectedConnectionId = id
        store.saveSelectedId(id)
        restoreFolders()
        reopen()
    }

    private fun reopen() {
        entries = emptyList()
        resetSession()
        if (loadedOnce) loadCurrent()
    }

    /** A saved NAS video points at the address of its day. Play it from where its connection is now. */
    internal fun current(video: VideoEntry): VideoEntry {
        if (!video.isNas) return video
        val conn = sources[video.nasSourceKey] ?: return video
        val src = conn.rebase(video.src)
        return if (src == video.src) video else video.copy(src = src)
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
                error = connectionFailure(failure, conn.protocol)
            } finally {
                if (isActive) loading = false
            }
        }
    }

    fun resetSaveError() { saveError = "" }

    /** A connection edited by hand keeps following the shared address and account only while it still matches them. */
    private fun NasProfile.after(id: String, edited: NasConnection?): NasProfile {
        val follows = edited != null && host.isNotEmpty() && edited.host.equals(host, ignoreCase = true)
        val same = edited != null && follows && edited.username == username && edited.password == password
        return copy(linked = if (follows) linked + id else linked - id, shared = if (same) shared + id else shared - id)
    }

    fun updateConnection(id: String, replacement: NasConnection?, onSaved: () -> Unit) {
        if (saving || readingConfig || configError) return
        saving = true
        saveError = ""
        viewModelScope.launch {
            val old = try {
                saves.withLock {
                    val previous = connections.find { it.id == id }
                    commit(when {
                        replacement == null -> connections.filterNot { it.id == id }
                        previous != null -> connections.map { if (it.id == id) replacement else it }
                        else -> connections + replacement
                    }, setOf(id), profile.after(id, replacement))
                    previous
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveError = "无法安全保存连接，请解锁设备后重试。也可以关闭保存密码。"
                return@launch
            } finally {
                saving = false
            }
            if (old != null && old.sourceKey() != replacement?.sourceKey()) {
                store.forgetFolders(old.sourceKey())
                recentFolders.remove(old.sourceKey())
                if (media.archive.target?.source == old.sourceKey()) media.archive.configure(null)
            }
            (replacement ?: old)?.let { setup.invalidate(it.protocol) }
            if (replacement?.protocol != NasProtocol.SMB) {
                viewModelScope.launch(Dispatchers.IO) { NasSmbPool.close(id) }
            }
            if (old == null || selectedConnectionId == id) {
                selectedConnectionId = replacement?.id ?: connections.firstOrNull()?.id.orEmpty()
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

    override fun onCleared() {
        loadJob?.cancel()
        thumbJobs.values.toList().forEach { it.cancel() }
        runCatching { session?.close() }
        super.onCleared()
    }
}
