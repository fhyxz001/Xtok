package com.tw.downloader.viewmodel

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import coil.imageLoader
import com.tw.downloader.TwApp
import com.tw.downloader.data.download.DownloadStore
import com.tw.downloader.data.network.readResponse
import com.tw.downloader.data.local.HistorySnapshot
import com.tw.downloader.data.model.*
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.data.repository.LocalMediaRepository
import com.tw.downloader.data.repository.MediaRepository
import com.tw.downloader.data.repository.deleteVideos
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request

@androidx.annotation.OptIn(UnstableApi::class)
class WaterfallViewModel(app: Application) : AndroidViewModel(app) {
    val repo = MediaRepository(app)
    private val historyDb = repo.historyDb
    private val localRepo = LocalMediaRepository(app, historyDb)

    private val json = Json { ignoreUnknownKeys = true }
    private val notificationManager by lazy {
        app.getSystemService(NotificationManager::class.java)
    }

    // ── Remote feed state ──
    private var history by mutableStateOf(HistorySnapshot())
    private val feed: FeedPager = FeedPager(
        scope = viewModelScope,
        fetch = { query, page ->
            repo.fetchMedia(query.range, page, query.perPage, query.category, query.sort)
        },
        onRefreshed = { prefetchVideoHeads(visibleItems.take(2).map { it.url }) },
        onRefreshFailed = { showToast("刷新失败，保留原列表：$it") },
    )
    val items: List<MediaItem> by derivedStateOf { feed.items.map(history::enrich) }
    val loading get() = feed.loading
    val loadingMore get() = feed.loadingMore
    val loadError get() = feed.loadError
    val loadMoreError get() = feed.loadMoreError
    val hasNext get() = feed.hasNext
    var perPage by mutableIntStateOf(repo.getPerPage())
        private set

    // Channel tabs & filters
    var currentRange by mutableStateOf(repo.getSavedRange())
        private set
    var selectedCategory by mutableStateOf("")
        private set
    var sortMode by mutableStateOf(repo.getSavedSort())
        private set
    var minDuration by mutableIntStateOf(repo.getSavedMinDuration())
        private set
    var onlyUndownloaded by mutableStateOf(repo.getSavedOnlyUndownloaded())
        private set
    var onlyFollowed by mutableStateOf(false)
        private set
    var showHidden by mutableStateOf(false)
        private set
    var authorFilter by mutableStateOf("")
        private set
    var searchQuery by mutableStateOf("")
        private set

    // Selection & downloads
    var selectMode by mutableStateOf(false)
        private set
    var selectedIds by mutableStateOf(emptySet<String>())
        private set
    private val downloadStore = DownloadStore(app, repo)
    private val downloads = DownloadQueue(viewModelScope, downloadStore::saveVideo) { item ->
        val saved = listOf(item.id, item.urlCd).filter { it.isNotBlank() }.associateWith { VideoStatus.DOWNLOADED }
        history = history.copy(statuses = history.statuses + saved)
    }
    val downloading get() = downloads.batchRunning
    fun downloadProgress(id: String) = downloads[id]
    fun isDownloaded(id: String, urlCd: String) =
        history.statuses[id] == VideoStatus.DOWNLOADED || history.statuses[urlCd] == VideoStatus.DOWNLOADED

    var requestWritePermission by mutableStateOf(false)
        private set
    private var pendingWrite: (() -> Unit)? = null
    var resolvingSourceIds by mutableStateOf(emptySet<String>())
        private set

    // Local videos state
    var localItems by mutableStateOf<List<LocalMediaItem>>(emptyList())
        private set
    var localLoading by mutableStateOf(false)
        private set
    var localSearchQuery by mutableStateOf("")
        private set
    var localSort by mutableStateOf(LocalSort.TIME_DESC)
        private set
    var localSelectMode by mutableStateOf(false)
        private set
    var localSelectedUris by mutableStateOf(emptySet<String>())
        private set
    val localThumbOverrides = mutableStateMapOf<String, String>()
    var pendingDeleteSender by mutableStateOf<IntentSender?>(null)
        private set
    private var permissionResult: CompletableDeferred<Boolean>? = null
    var deleting by mutableStateOf(false)
        private set
    var localError by mutableStateOf("")
        private set

    // History & authors state
    internal val likes = (app as TwApp).likeStore.let { store ->
        VideoLikes(viewModelScope, store::load, store::save, ::showToast)
    }
    val historyStats get() = history.stats
    val follows get() = history.follows
    val blocks get() = history.blocks
    val historyRecords get() = history.records
    fun relation(handle: String) = history.relation(handle)
    var historyStatusFilter by mutableStateOf<String?>(null)
        private set

    // Proxy & probe state
    var proxyConfig by mutableStateOf(repo.getProxyConfig())
        private set
    var probingProxy by mutableStateOf(false)
        private set
    var probeResult by mutableStateOf<ProbeResult?>(null)
        private set
    var probingSchemeId by mutableStateOf<String?>(null)
        private set

    // Player prefs
    var playerPrefs by mutableStateOf(repo.getPlayerPrefs())
        private set

    // Settings & update state
    var checkingUpdate by mutableStateOf(false)
        private set
    var updateError by mutableStateOf("")
        private set
    var updateDownloading by mutableStateOf(false)
        private set
    var updateProgress by mutableIntStateOf(0)
        private set
    var showUpdateDialog by mutableStateOf(false)
        private set
    var latestVersion by mutableStateOf("")
        private set
    var latestApkUrl by mutableStateOf("")
        private set

    // Transient UI toast message
    var toastMessage by mutableStateOf<String?>(null)
        private set

    private var historyJob: Job? = null
    private var prefetchJob: Job? = null
    private var localLoadJob: Job? = null
    private var thumbJob: Job? = null

    fun showToast(message: String) {
        toastMessage = message
    }

    fun clearToast() {
        toastMessage = null
    }

    // ── Computed filtered/sorted views ──

    val hiddenCount by derivedStateOf { items.count { it.ignored || it.authorRelation == AuthorRelation.BLOCK } }

    val downloadedTotalCount by derivedStateOf { items.count { it.downloaded } }

    val activeFilterCount: Int
        get() {
            var n = 0
            if (selectedCategory.isNotEmpty()) n++
            if (sortMode != WaterfallSort.DEFAULT) n++
            if (minDuration > 0) n++
            if (onlyUndownloaded) n++
            if (onlyFollowed) n++
            if (authorFilter.isNotEmpty()) n++
            if (showHidden) n++
            return n
        }

    val visibleItems by derivedStateOf {
        val kw = searchQuery.trim().lowercase()
        val af = authorFilter.trim().lowercase()
        val filtered = items.filter { item ->
            if (!showHidden && (item.ignored || item.authorRelation == AuthorRelation.BLOCK)) return@filter false
            if (onlyUndownloaded && item.downloaded) return@filter false
            if (onlyFollowed && item.authorRelation != AuthorRelation.FOLLOW) return@filter false
            if (minDuration > 0 && item.duration != null && item.duration < minDuration) return@filter false
            if (af.isNotEmpty() && item.tweetAccount.lowercase() != af) return@filter false
            if (kw.isNotEmpty()) {
                val matchTitle = item.title.lowercase().contains(kw)
                val matchId = item.id.lowercase().contains(kw)
                val matchAuthor = item.tweetAccount.lowercase().contains(kw)
                if (!matchTitle && !matchId && !matchAuthor) return@filter false
            }
            true
        }

        when (sortMode) {
            WaterfallSort.DEFAULT -> filtered
            WaterfallSort.PV -> filtered.sortedByDescending { it.pv ?: 0L }
            WaterfallSort.FAVORITE -> filtered.sortedByDescending { it.favorite ?: 0L }
            WaterfallSort.NEWEST -> filtered.sortedByDescending {
                FormatUtils.parseTimestampMs(it.postedAt) ?: 0L
            }
            WaterfallSort.DURATION_DESC -> filtered.sortedByDescending { it.duration ?: 0L }
            WaterfallSort.DURATION_ASC -> filtered.sortedBy { it.duration ?: Long.MAX_VALUE }
        }
    }

    val visibleLocalItems by derivedStateOf {
        val kw = localSearchQuery.trim().lowercase()
        val filtered = if (kw.isEmpty()) localItems else localItems.filter {
            it.title.lowercase().contains(kw) ||
                it.displayName.lowercase().contains(kw) ||
                it.tweetAccount.lowercase().contains(kw) ||
                it.id.lowercase().contains(kw)
        }
        when (localSort) {
            LocalSort.TIME_DESC -> filtered.sortedByDescending { it.dateModifiedSec }
            LocalSort.TIME_ASC -> filtered.sortedBy { it.dateModifiedSec }
            LocalSort.NAME_ASC -> filtered.sortedBy { it.title.lowercase() }
            LocalSort.NAME_DESC -> filtered.sortedByDescending { it.title.lowercase() }
            LocalSort.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
            LocalSort.SIZE_ASC -> filtered.sortedBy { it.sizeBytes }
        }
    }

    init {
        refreshHistoryState()
        loadData()
    }

    // ── Proxy ──

    fun updateProxyConfig(newConfig: ProxyConfig) {
        if (proxyConfig == newConfig) return
        proxyConfig = newConfig
        repo.saveProxyConfig(newConfig)
        repo.refreshApi()
        if (loading || loadError.isNotEmpty()) loadData()
    }

    fun testProxyConnectivity(scheme: ProxyScheme? = null, schemeTag: String? = null) {
        if (probingProxy) return
        val targetScheme = scheme ?: if (proxyConfig.enabled && proxyConfig.selectedId.isNotEmpty()) {
            proxyConfig.schemes.find { it.id == proxyConfig.selectedId }
        } else {
            null
        }
        viewModelScope.launch {
            probingProxy = true
            probingSchemeId = schemeTag
            probeResult = null
            try {
                val res = repo.probeSource(targetScheme)
                probeResult = res
                val mode = if (targetScheme != null) "代理" else "直连"
                showToast(if (res.ok) "${mode}连接正常 (${res.elapsedMs}ms)" else "${mode}连接失败")
            } finally {
                probingProxy = false
                probingSchemeId = null
            }
        }
    }

    fun clearProbeResult() {
        probeResult = null
    }

    // ── Remote feed actions ──

    fun changeRange(range: FeedRange) {
        if (range == currentRange && loadError.isEmpty()) return
        currentRange = range
        repo.saveRange(range)
        loadData()
    }

    fun changeCategory(slug: String) {
        if (slug == selectedCategory) return
        selectedCategory = slug
        loadData()
    }

    fun changeSort(sort: WaterfallSort) {
        if (sort == sortMode) return
        val serverChanged = sortMode.serverSort != sort.serverSort
        sortMode = sort
        repo.saveSort(sort)
        if (serverChanged) {
            loadData()
        }
    }

    fun changeMinDuration(seconds: Int) {
        minDuration = seconds
        repo.saveMinDuration(seconds)
    }

    fun toggleOnlyUndownloaded() {
        onlyUndownloaded = !onlyUndownloaded
        repo.saveOnlyUndownloaded(onlyUndownloaded)
    }

    fun toggleOnlyFollowed() {
        onlyFollowed = !onlyFollowed
    }

    fun toggleShowHidden() {
        showHidden = !showHidden
    }

    fun filterByAuthor(handle: String) {
        val clean = handle.trim().trimStart('@')
        authorFilter = if (authorFilter.equals(clean, ignoreCase = true)) "" else clean
    }

    fun updateSearchQuery(q: String) {
        searchQuery = q
    }

    fun clearFilters() {
        selectedCategory = ""
        sortMode = WaterfallSort.DEFAULT
        repo.saveSort(sortMode)
        minDuration = 0
        repo.saveMinDuration(0)
        onlyUndownloaded = false
        repo.saveOnlyUndownloaded(false)
        onlyFollowed = false
        showHidden = false
        authorFilter = ""
        searchQuery = ""
        loadData()
    }

    fun updatePerPage(value: Int) {
        if (value !in ALLOWED_PER_PAGE || value == perPage) return
        perPage = value
        repo.savePerPage(value)
        loadData()
    }

    fun loadData() {
        prefetchJob?.cancel()
        if (!downloading) clearSelection()
        feed.refresh(FeedQuery(currentRange, selectedCategory, sortMode.serverSort, perPage))
    }

    fun loadMore(isManualRetry: Boolean = false) {
        if (!isManualRetry && searchQuery.isNotBlank()) return
        feed.more(isManualRetry)
    }

    fun resolveSource(item: MediaItem) {
        if (item.urlCd.isEmpty() || item.id in resolvingSourceIds) return
        resolvingSourceIds = resolvingSourceIds + item.id
        viewModelScope.launch {
            try {
                val info = repo.fetchMovieSourceInfo(item.urlCd)
                if (info.tweetUrl.isNotEmpty() || info.authorUrl.isNotEmpty()) {
                    feed.updateSource(item, info)
                    showToast("已补全原帖与作者链接")
                } else {
                    showToast("未找到原帖或作者链接")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                showToast("获取来源失败：${e.message ?: "网络错误"}")
            } finally {
                resolvingSourceIds = resolvingSourceIds - item.id
            }
        }
    }

    // ── Selection ──

    fun toggleSelectMode() {
        selectMode = !selectMode
        if (!selectMode) selectedIds = emptySet()
    }

    fun toggleSelect(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
        if (selectedIds.isNotEmpty() && !selectMode) selectMode = true
    }

    fun toggleSelectAllVisible() {
        val visibleIds = visibleItems.map { it.id }.toSet()
        selectedIds = if (visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }) {
            selectedIds - visibleIds
        } else {
            selectedIds + visibleIds
        }
    }

    fun selectUndownloadedVisible() {
        val undl = visibleItems.filter { !it.downloaded }.map { it.id }.toSet()
        selectedIds = selectedIds + undl
        if (selectedIds.isNotEmpty()) selectMode = true
    }

    fun clearSelection() {
        selectedIds = emptySet()
        selectMode = false
    }

    // ── History & Authors ──

    fun refreshHistoryState() {
        historyJob?.cancel()
        val filter = historyStatusFilter
        historyJob = viewModelScope.launch {
            try {
                history = withContext(Dispatchers.IO) { historyDb.snapshot(filter) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showToast("读取历史失败：${error.message}")
            }
        }
    }

    fun setHistoryFilter(status: String?) {
        historyStatusFilter = status
        refreshHistoryState()
    }

    private fun editHistory(write: () -> Unit, onSuccess: () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { write() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showToast("历史记录更新失败：${error.message}")
                return@launch
            }
            refreshHistoryState()
            onSuccess()
        }
    }

    fun setAuthorRelation(handle: String, relation: AuthorRelation, note: String = "") {
        val clean = handle.trim().trimStart('@')
        if (clean.isEmpty()) return
        editHistory({ historyDb.setAuthorRelation(clean, relation, note) }) {
            val lower = historyDb.normalizeHandle(clean)
            localItems = localItems.map {
                if (historyDb.normalizeHandle(it.tweetAccount) == lower) it.copy(authorRelation = relation) else it
            }
            showToast(when (relation) {
                AuthorRelation.FOLLOW -> "已关注 @$clean"
                AuthorRelation.BLOCK -> "已屏蔽 @$clean"
                AuthorRelation.NONE -> "已取消对 @$clean 的标记"
            })
        }
    }

    fun toggleIgnore(item: MediaItem) {
        val nextIgnored = !item.ignored
        editHistory({
            if (nextIgnored) {
                historyDb.recordVideoStatus(
                    videoId = item.id, status = VideoStatus.IGNORED, title = item.title,
                    thumbnail = item.thumbnail, url = item.url, tweetUrl = item.tweetUrl,
                    tweetAccount = item.tweetAccount, authorUrl = item.authorUrl, urlCd = item.urlCd,
                    duration = item.duration, pv = item.pv, favorite = item.favorite, postedAt = item.postedAt,
                )
            } else {
                historyDb.restoreIgnored(item.id, item.urlCd)
            }
        }) {
            if (nextIgnored) selectedIds = selectedIds - item.id
            showToast(if (nextIgnored) "已忽略（可在管理-历史中恢复）" else "已恢复显示")
        }
    }

    fun removeHistoryRecord(id: String) {
        editHistory({ check(historyDb.removeVideoRecord(id)) { "记录不存在" } }) {
            showToast("已移除记录（可再次下载）")
        }
    }

    // ── Downloads ──

    private fun withStorageAccess(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || ContextCompat.checkSelfPermission(
                getApplication(), Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else if (pendingWrite == null) {
            pendingWrite = action
            requestWritePermission = true
        }
    }

    fun onWritePermissionLaunched() { requestWritePermission = false }

    fun onWritePermissionResult(granted: Boolean) {
        val action = pendingWrite ?: return
        pendingWrite = null
        if (granted) action() else showToast("需要存储权限才能保存或删除视频")
    }

    fun downloadSelected() {
        if (downloading) {
            downloads.cancelBatch()
            return
        }
        val selected = items.filter { it.id in selectedIds }
        withStorageAccess {
            val started = downloads.start(selected, isBatch = true, onProgress = ::updateBatchNotification) { result ->
                if (result.cancelled) {
                    cancelNotification(TwApp.NOTIFICATION_DOWNLOAD_BATCH)
                    showToast("已停止批量下载，已保存 ${result.saved} 个")
                } else {
                    selectedIds = selectedIds.intersect(result.failures.keys)
                    selectMode = selectedIds.isNotEmpty()
                    val message = if (result.failures.isEmpty()) "下载完成 (${result.saved} 个)"
                        else "下载完成 (${result.saved} 成功，${result.failures.size} 失败)"
                    showToast(message)
                    showCompletionNotification(TwApp.NOTIFICATION_DOWNLOAD_BATCH, message)
                }
                refreshHistoryState()
                loadLocalVideos()
            }
            if (!started) showToast("所选视频已下载或正在下载")
        }
    }

    fun downloadSingle(entry: VideoEntry) {
        if (entry.id.isBlank() || entry.src.isBlank() || entry.isLocal || entry.isNas) return
        if (downloads.cancelSingle(entry.id)) return
        if (downloads[entry.id] != null) {
            showToast("该视频正在批量下载中")
            return
        }
        if (isDownloaded(entry.id, entry.urlCd)) return
        val item = items.find { it.id == entry.id } ?: MediaItem(
            id = entry.id, url = entry.src, thumbnail = entry.poster, title = entry.title,
            duration = entry.durationSec, favorite = entry.favorite, pv = entry.pv,
            commentCount = entry.commentCount, postedAt = entry.postedAt, tweetUrl = entry.tweetUrl,
            tweetAccount = entry.tweetAccount, authorUrl = entry.authorUrl, urlCd = entry.urlCd,
        )
        val notifId = TwApp.NOTIFICATION_DOWNLOAD_SINGLE + item.id.hashCode()
        withStorageAccess {
            downloads.start(listOf(item), isBatch = false, onProgress = { _, _, percent ->
                updateSingleNotification(notifId, item.title, percent)
            }) { result ->
                if (result.cancelled) {
                    cancelNotification(notifId)
                    showToast("已取消下载")
                } else {
                    val message = result.failures[item.id]?.let { "下载失败：$it" } ?: "下载完成：${item.title.take(24)}"
                    showToast(message)
                    showCompletionNotification(notifId, message)
                }
                if (result.saved > 0 || result.cancelled) {
                    refreshHistoryState()
                    loadLocalVideos()
                }
            }
        }
    }

    // ── Local videos ──

    fun loadLocalVideos() {
        localLoadJob?.cancel()
        thumbJob?.cancel()
        localLoadJob = viewModelScope.launch {
            localLoading = true
            localError = ""
            try {
                val list = localRepo.listLocalVideos()
                localItems = list
                val uris = list.mapTo(mutableSetOf()) { it.uri }
                localSelectedUris = localSelectedUris.intersect(uris)
                localThumbOverrides.keys.retainAll(uris)
                generateMissingLocalThumbs(list)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                localError = if (error is SecurityException) "请授权读取本地视频" else "读取视频失败：${error.message}"
                if (localItems.isNotEmpty()) showToast(localError)
            } finally {
                if (isActive) localLoading = false
            }
        }
    }

    private fun generateMissingLocalThumbs(list: List<LocalMediaItem>) {
        val previous = thumbJob
        thumbJob = viewModelScope.launch {
            previous?.join()
            val pending = list.filter { it.coverPath == null }.iterator()
            // The iterator is confined to Main; only frame extraction runs on IO.
            repeat(3) {
                launch {
                    while (pending.hasNext()) {
                        val item = pending.next()
                        val path = localRepo.ensureVideoThumbnail(item) ?: continue
                        localThumbOverrides[item.uri] = path
                    }
                }
            }
        }
    }

    fun updateLocalSearch(q: String) {
        localSearchQuery = q
        if (localSelectedUris.isNotEmpty()) {
            localSelectedUris = localSelectedUris.intersect(visibleLocalItems.mapTo(mutableSetOf()) { it.uri })
        }
    }

    fun updateLocalSort(sort: LocalSort) {
        localSort = sort
    }

    fun toggleLocalSelectMode() {
        localSelectMode = !localSelectMode
        if (!localSelectMode) localSelectedUris = emptySet()
    }

    fun toggleLocalSelect(uri: String) {
        localSelectedUris = if (uri in localSelectedUris) localSelectedUris - uri else localSelectedUris + uri
        if (localSelectedUris.isNotEmpty() && !localSelectMode) localSelectMode = true
    }

    fun toggleLocalSelectAll() {
        val all = visibleLocalItems.map { it.uri }.toSet()
        localSelectedUris = if (all.isNotEmpty() && all.all { it in localSelectedUris }) {
            localSelectedUris - all
        } else {
            localSelectedUris + all
        }
    }

    fun clearLocalSelection() {
        localSelectedUris = emptySet()
        localSelectMode = false
    }

    fun deleteLocalItems(targets: List<LocalMediaItem>) {
        if (targets.isEmpty() || deleting) return
        withStorageAccess {
            viewModelScope.launch {
                deleting = true
                try {
                    val result = deleteVideos(targets, localRepo::deleteLocalVideo) { sender ->
                        val reply = CompletableDeferred<Boolean>()
                        permissionResult = reply
                        pendingDeleteSender = sender
                        reply.await()
                    }
                    localSelectedUris = localSelectedUris - result.deleted
                    localSelectMode = localSelectedUris.isNotEmpty()
                    showToast(buildString {
                        append("已删除 ${result.deleted.size} 个本地视频")
                        if (result.failed > 0) append("，失败 ${result.failed} 个")
                        if (result.skipped > 0) append("，已取消 ${result.skipped} 个")
                    })
                    loadLocalVideos()
                    refreshHistoryState()
                } finally {
                    deleting = false
                    pendingDeleteSender = null
                    permissionResult = null
                }
            }
        }
    }

    fun onDeletePermissionLaunched() { pendingDeleteSender = null }

    fun onPendingDeleteResolved(approved: Boolean) {
        permissionResult?.complete(approved)
    }

    fun replaceLocalCover(videoId: String, imageUri: Uri) {
        viewModelScope.launch {
            val ok = localRepo.replaceCoverFromUri(videoId, imageUri)
            if (ok) {
                showToast("封面已替换")
                loadLocalVideos()
            } else {
                showToast("替换封面失败")
            }
        }
    }

    fun captureLocalCover(videoId: String, videoUri: String, positionMs: Long) {
        viewModelScope.launch {
            val ok = localRepo.captureCoverFromVideo(videoId, videoUri, positionMs)
            if (ok) {
                showToast("已将当前帧设为封面")
                loadLocalVideos()
            } else {
                showToast("截帧失败")
            }
        }
    }

    // ── Player preferences ──

    fun togglePlayerMuted() {
        val next = playerPrefs.copy(muted = !playerPrefs.muted)
        playerPrefs = next
        repo.savePlayerPrefs(next)
    }

    fun togglePlayerLoop() {
        val next = playerPrefs.copy(loop = !playerPrefs.loop)
        playerPrefs = next
        repo.savePlayerPrefs(next)
    }

    fun cyclePlayerRate() {
        val speeds = listOf(1f, 1.25f, 1.5f, 2f)
        val idx = speeds.indexOfFirst { kotlin.math.abs(it - playerPrefs.playbackRate) < 0.01f }
        val nextRate = speeds[(idx + 1) % speeds.size]
        val next = playerPrefs.copy(playbackRate = nextRate)
        playerPrefs = next
        repo.savePlayerPrefs(next)
    }

    fun setPlayerRate(rate: Float) {
        val safe = if (rate in listOf(1f, 1.25f, 1.5f, 2f)) rate else 1f
        val next = playerPrefs.copy(playbackRate = safe)
        playerPrefs = next
        repo.savePlayerPrefs(next)
    }

    // ── Video prefetch & cache ──

    fun prefetchVideoHeads(urls: List<String>) {
        prefetchJob?.cancel()
        if (urls.isEmpty()) return
        val app = getApplication<Application>()
        val client = repo.getPlaybackClient()
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            VideoCacheManager.prefetchHeads(app, client, urls)
        }
    }

    // ── Settings & App Update ──

    var clearingCache by mutableStateOf(false)
        private set

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun clearAppCache() {
        if (clearingCache) return
        viewModelScope.launch {
            clearingCache = true
            try {
                prefetchJob?.cancelAndJoin()
                thumbJob?.cancelAndJoin()
                val app = getApplication<Application>()
                app.imageLoader.memoryCache?.clear()
                localThumbOverrides.clear()
                withContext(Dispatchers.IO) {
                    VideoCacheManager.clearCache(app)
                    app.imageLoader.diskCache?.clear()
                    for (name in listOf("local_thumbs", "nas_thumbs", "thumbnails")) {
                        val dir = app.cacheDir.resolve(name)
                        check(!dir.exists() || dir.deleteRecursively()) { "部分缩略图无法清除" }
                    }
                }
                showToast("缓存已清除")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                showToast("缓存清理失败：${failure.message}")
            } finally {
                clearingCache = false
            }
        }
    }

    fun dismissUpdateDialog() {
        if (updateDownloading) return
        showUpdateDialog = false
        updateError = ""
    }

    fun checkUpdate() {
        if (checkingUpdate || updateDownloading) return
        viewModelScope.launch {
            checkingUpdate = true
            updateError = ""
            try {
                val (version, apkUrl, upToDate) = withContext(Dispatchers.IO) {
                    val client = repo.buildClient()
                    val request = Request.Builder()
                        .url("https://api.github.com/repos/fhyxz001/twAndroid/releases/latest")
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    client.newCall(request).readResponse { response ->
                        if (!response.isSuccessful) throw Exception("HTTP ${response.code}")
                        val body = response.body?.string() ?: throw Exception("空响应")
                        val release = json.decodeFromString<GitHubRelease>(body)
                        val apkAsset = release.assets.firstOrNull { it.name.endsWith(".apk") }
                            ?: throw Exception("未找到 APK 下载文件")
                        val app = getApplication<Application>()
                        val currentVersion = app.packageManager
                            .getPackageInfo(app.packageName, 0).versionName ?: ""
                        val releaseDate = release.tag_name.removePrefix("v").substringBefore('-')
                        Triple(release.tag_name, apkAsset.browser_download_url, releaseDate == currentVersion)
                    }
                }
                latestVersion = version
                latestApkUrl = if (upToDate) "" else apkUrl
                showUpdateDialog = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                updateError = e.message ?: "检查更新失败"
                latestVersion = ""
                latestApkUrl = ""
                showUpdateDialog = true
            } finally {
                checkingUpdate = false
            }
        }
    }

    fun downloadUpdate() {
        if (latestApkUrl.isEmpty() || updateDownloading) return
        withStorageAccess {
            viewModelScope.launch {
                updateDownloading = true
                updateProgress = 0
                updateError = ""
                try {
                    val name = downloadStore.saveUpdate(latestApkUrl, latestVersion) { progress ->
                        withContext(Dispatchers.Main) { updateProgress = progress.percent }
                    }
                    updateProgress = 100
                    showUpdateDialog = false
                    showToast("更新包已下载: $name")
                    showCompletionNotification(TwApp.NOTIFICATION_DOWNLOAD_SINGLE, "更新包已下载: $name")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    updateError = error.message ?: "下载失败"
                } finally {
                    updateDownloading = false
                }
            }
        }
    }

    // ── Safe Notification helpers (Android 13+ permission guard) ──

    private fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                getApplication(),
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun safeNotify(id: Int, builder: NotificationCompat.Builder) {
        if (!canNotify()) return
        try {
            notificationManager.notify(id, builder.build())
        } catch (_: SecurityException) {
        }
    }

    private fun cancelNotification(id: Int) {
        try {
            notificationManager.cancel(id)
        } catch (_: Exception) {
        }
    }

    private fun updateBatchNotification(current: Int, total: Int, percent: Int) {
        safeNotify(
            TwApp.NOTIFICATION_DOWNLOAD_BATCH,
            NotificationCompat.Builder(getApplication(), TwApp.CHANNEL_DOWNLOAD)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("下载中 ($current/$total)")
                .setContentText("$percent%")
                .setProgress(100, percent, false)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true),
        )
    }

    private fun updateSingleNotification(notifId: Int, title: String, percent: Int) {
        safeNotify(
            notifId,
            NotificationCompat.Builder(getApplication(), TwApp.CHANNEL_DOWNLOAD)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("下载中")
                .setContentText(title.take(40))
                .setProgress(100, percent, false)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true),
        )
    }

    private fun showCompletionNotification(notifId: Int, text: String) {
        safeNotify(
            notifId,
            NotificationCompat.Builder(getApplication(), TwApp.CHANNEL_DOWNLOAD)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(text)
                .setAutoCancel(true),
        )
    }
}

@Serializable
private data class GitHubRelease(
    val tag_name: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
private data class GitHubAsset(
    val name: String = "",
    val browser_download_url: String = "",
)
