package com.tw.downloader.viewmodel

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ContentValues
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.tw.downloader.TwApp
import com.tw.downloader.data.download.MultiThreadDownloader
import com.tw.downloader.data.model.*
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.data.repository.LocalMediaRepository
import com.tw.downloader.data.repository.MediaRepository
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

@androidx.annotation.OptIn(UnstableApi::class)
class WaterfallViewModel(app: Application) : AndroidViewModel(app) {
    val repo = MediaRepository(app)
    private val historyDb = repo.historyDb
    val localRepo = LocalMediaRepository(app, historyDb)

    private val json = Json { ignoreUnknownKeys = true }
    private val notificationManager by lazy {
        app.getSystemService(NotificationManager::class.java)
    }

    // ── Remote feed state ──
    var items by mutableStateOf<List<MediaItem>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    var loadError by mutableStateOf("")
        private set
    var loadMoreError by mutableStateOf("")
        private set
    var currentPage by mutableIntStateOf(0)
        private set
    var hasNext by mutableStateOf(true)
        private set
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
    var downloadedIds by mutableStateOf(emptySet<String>())
        private set
    var downloading by mutableStateOf(false)
        private set
    var downloadingIds by mutableStateOf(emptySet<String>())
        private set
    var downloadProgressMap by mutableStateOf(emptyMap<String, Int>())
        private set
    var downloadSpeedMap by mutableStateOf(emptyMap<String, Long>())
        private set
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
    var localSelectedIds by mutableStateOf(emptySet<String>())
        private set
    var localThumbOverrides by mutableStateOf(emptyMap<String, String>())
        private set
    var pendingDeleteSender by mutableStateOf<IntentSender?>(null)
        private set
    private var pendingDeleteItem: LocalMediaItem? = null

    // History & authors state
    var historyStats by mutableStateOf(HistoryStats())
        private set
    var follows by mutableStateOf<List<AuthorRecord>>(emptyList())
        private set
    var blocks by mutableStateOf<List<AuthorRecord>>(emptyList())
        private set
    var historyRecords by mutableStateOf<List<HistoryRecord>>(emptyList())
        private set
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
    var showSettings by mutableStateOf(false)
        private set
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

    private var requestSeq = 0
    private var fetchJob: Job? = null
    private var loadMoreJob: Job? = null
    private var downloadJob: Job? = null
    private var prefetchJob: Job? = null
    private val singleDownloadJobs = mutableMapOf<String, Job>()

    init {
        refreshHistoryState()
        loadData()
        loadLocalVideos()
    }

    fun showToast(message: String) {
        toastMessage = message
    }

    fun clearToast() {
        toastMessage = null
    }

    // ── Computed filtered/sorted views ──

    val hiddenCount: Int
        get() = items.count { it.ignored || it.authorRelation == AuthorRelation.BLOCK }

    val downloadedTotalCount: Int
        get() = items.count { it.downloaded }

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

    val visibleItems: List<MediaItem>
        get() {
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

            return when (sortMode) {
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

    val visibleLocalItems: List<LocalMediaItem>
        get() {
            val kw = localSearchQuery.trim().lowercase()
            val filtered = if (kw.isEmpty()) localItems else localItems.filter {
                it.title.lowercase().contains(kw) ||
                    it.displayName.lowercase().contains(kw) ||
                    it.tweetAccount.lowercase().contains(kw) ||
                    it.id.lowercase().contains(kw)
            }
            return when (localSort) {
                LocalSort.TIME_DESC -> filtered.sortedByDescending { it.dateModifiedSec }
                LocalSort.TIME_ASC -> filtered.sortedBy { it.dateModifiedSec }
                LocalSort.NAME_ASC -> filtered.sortedBy { it.title.lowercase() }
                LocalSort.NAME_DESC -> filtered.sortedByDescending { it.title.lowercase() }
                LocalSort.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
                LocalSort.SIZE_ASC -> filtered.sortedBy { it.sizeBytes }
            }
        }

    // ── Proxy ──

    fun refreshProxy() {
        proxyConfig = repo.getProxyConfig()
        repo.refreshApi()
    }

    fun updateProxyConfig(newConfig: ProxyConfig) {
        proxyConfig = newConfig
        repo.saveProxyConfig(newConfig)
        repo.refreshApi()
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
        sortMode = sort
        repo.saveSort(sort)
        if (sort == WaterfallSort.PV || sort == WaterfallSort.FAVORITE) {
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
        if (value !in ALLOWED_PER_PAGE) return
        perPage = value
        repo.savePerPage(value)
        loadData()
    }

    fun loadData() {
        val seq = ++requestSeq
        fetchJob?.cancel()
        loadMoreJob?.cancel()
        prefetchJob?.cancel()

        fetchJob = viewModelScope.launch {
            loading = true
            loadingMore = false
            loadError = ""
            loadMoreError = ""
            selectedIds = emptySet()
            try {
                val pageResult = repo.fetchMedia(
                    range = currentRange,
                    page = 1,
                    perPage = perPage,
                    category = selectedCategory,
                    sort = sortMode.serverSort,
                )
                if (seq != requestSeq) return@launch
                val enriched = enrichItemsWithHistory(pageResult.items)
                items = enriched
                currentPage = pageResult.page
                hasNext = pageResult.hasNext
                // Warm the first videos' headers so opening the player is instant.
                prefetchVideoHeads(enriched.take(2).map { it.url })
            } catch (e: Exception) {
                if (seq != requestSeq) return@launch
                items = emptyList()
                hasNext = false
                loadError = e.message ?: "加载失败"
            } finally {
                if (seq == requestSeq) loading = false
            }
        }
    }

    fun loadMore(isManualRetry: Boolean = false) {
        if (loading || loadingMore || !hasNext) return
        if (!isManualRetry && (loadMoreError.isNotEmpty() || searchQuery.isNotBlank())) return

        val seq = requestSeq
        val nextPage = currentPage + 1
        loadMoreJob = viewModelScope.launch {
            loadingMore = true
            loadMoreError = ""
            try {
                val pageResult = repo.fetchMedia(
                    range = currentRange,
                    page = nextPage,
                    perPage = perPage,
                    category = selectedCategory,
                    sort = sortMode.serverSort,
                )
                if (seq != requestSeq) return@launch
                val existingIds = items.mapTo(mutableSetOf()) { it.id }
                val uniqueNew = pageResult.items.filter { it.id !in existingIds }
                val enrichedNew = enrichItemsWithHistory(uniqueNew)
                if (enrichedNew.isNotEmpty()) {
                    items = items + enrichedNew
                }
                currentPage = pageResult.page
                hasNext = pageResult.items.isNotEmpty() && uniqueNew.isNotEmpty() && pageResult.hasNext
            } catch (e: Exception) {
                if (seq != requestSeq) return@launch
                loadMoreError = e.message ?: "加载更多失败"
            } finally {
                if (seq == requestSeq) loadingMore = false
            }
        }
    }

    private suspend fun enrichItemsWithHistory(raw: List<MediaItem>): List<MediaItem> =
        withContext(Dispatchers.IO) {
            val lookupIds = raw.flatMap { listOfNotNull(it.id, it.urlCd.takeIf { cd -> cd.isNotEmpty() }) }
            val statusMap = historyDb.getStatusMap(lookupIds)
            val (dlIds, dlUrlCds) = historyDb.getDownloadedIdAndUrlCdSets()
            val (followsSet, blocksSet) = historyDb.getAuthorSets()

            raw.map { item ->
                val hist = statusMap[item.id] ?: item.urlCd.takeIf { it.isNotEmpty() }?.let { statusMap[it] }
                val normHandle = historyDb.normalizeHandle(item.tweetAccount)
                val rel = when {
                    normHandle.isNotEmpty() && normHandle in followsSet -> AuthorRelation.FOLLOW
                    normHandle.isNotEmpty() && normHandle in blocksSet -> AuthorRelation.BLOCK
                    else -> AuthorRelation.NONE
                }
                val isDl = hist == VideoStatus.DOWNLOADED ||
                    item.id in dlIds ||
                    (item.urlCd.isNotEmpty() && item.urlCd in dlUrlCds)
                item.copy(
                    downloaded = isDl,
                    deletedBefore = hist == VideoStatus.DELETED && !isDl,
                    ignored = hist == VideoStatus.IGNORED,
                    authorRelation = rel,
                )
            }
        }

    private fun refreshItemsMetadataFromDb() {
        viewModelScope.launch {
            val current = items
            if (current.isNotEmpty()) {
                items = enrichItemsWithHistory(current)
            }
        }
    }

    fun resolveSource(item: MediaItem) {
        if (item.urlCd.isEmpty() || item.id in resolvingSourceIds) return
        resolvingSourceIds = resolvingSourceIds + item.id
        viewModelScope.launch {
            try {
                val info = repo.fetchMovieSourceInfo(item.urlCd)
                if (info.tweetUrl.isNotEmpty() || info.authorUrl.isNotEmpty()) {
                    val (followsSet, blocksSet) = withContext(Dispatchers.IO) { historyDb.getAuthorSets() }
                    val norm = historyDb.normalizeHandle(info.tweetAccount.ifEmpty { item.tweetAccount })
                    val rel = when {
                        norm in followsSet -> AuthorRelation.FOLLOW
                        norm in blocksSet -> AuthorRelation.BLOCK
                        else -> item.authorRelation
                    }
                    items = items.map {
                        if (it.id == item.id) {
                            it.copy(
                                tweetUrl = info.tweetUrl.ifEmpty { it.tweetUrl },
                                tweetAccount = info.tweetAccount.ifEmpty { it.tweetAccount },
                                authorUrl = info.authorUrl.ifEmpty { it.authorUrl },
                                authorRelation = rel,
                            )
                        } else it
                    }
                    showToast("已补全原帖与作者链接")
                } else {
                    showToast("未找到原帖或作者链接")
                }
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
        viewModelScope.launch(Dispatchers.IO) {
            val stats = historyDb.getStats()
            val (f, b) = historyDb.listAuthors()
            val hist = historyDb.listHistory(historyStatusFilter)
            val (dlIds, dlCds) = historyDb.getDownloadedIdAndUrlCdSets()
            withContext(Dispatchers.Main) {
                historyStats = stats
                follows = f
                blocks = b
                historyRecords = hist
                downloadedIds = dlIds + dlCds
            }
        }
    }

    fun setHistoryFilter(status: String?) {
        historyStatusFilter = status
        viewModelScope.launch(Dispatchers.IO) {
            val hist = historyDb.listHistory(status)
            withContext(Dispatchers.Main) { historyRecords = hist }
        }
    }

    fun setAuthorRelation(handle: String, relation: AuthorRelation, note: String = "") {
        val clean = handle.trim().trimStart('@')
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            historyDb.setAuthorRelation(clean, relation, note)
            val lower = historyDb.normalizeHandle(clean)
            withContext(Dispatchers.Main) {
                items = items.map {
                    if (historyDb.normalizeHandle(it.tweetAccount) == lower) {
                        it.copy(authorRelation = relation)
                    } else it
                }
                localItems = localItems.map {
                    if (historyDb.normalizeHandle(it.tweetAccount) == lower) {
                        it.copy(authorRelation = relation)
                    } else it
                }
                showToast(
                    when (relation) {
                        AuthorRelation.FOLLOW -> "已关注 @$clean"
                        AuthorRelation.BLOCK -> "已屏蔽 @$clean"
                        AuthorRelation.NONE -> "已取消对 @$clean 的标记"
                    }
                )
            }
            refreshHistoryState()
        }
    }

    fun toggleIgnore(item: MediaItem) {
        val nextIgnored = !item.ignored
        viewModelScope.launch(Dispatchers.IO) {
            if (nextIgnored) {
                historyDb.recordVideoStatus(
                    videoId = item.id,
                    status = VideoStatus.IGNORED,
                    title = item.title,
                    thumbnail = item.thumbnail,
                    url = item.url,
                    tweetUrl = item.tweetUrl,
                    tweetAccount = item.tweetAccount,
                    authorUrl = item.authorUrl,
                    urlCd = item.urlCd,
                    duration = item.duration,
                    pv = item.pv,
                    favorite = item.favorite,
                    postedAt = item.postedAt,
                )
            } else {
                historyDb.removeVideoRecord(item.id)
            }
            withContext(Dispatchers.Main) {
                items = items.map { if (it.id == item.id) it.copy(ignored = nextIgnored) else it }
                if (nextIgnored) selectedIds = selectedIds - item.id
                showToast(if (nextIgnored) "已忽略（可在管理-历史中恢复）" else "已恢复显示")
            }
            refreshHistoryState()
        }
    }

    fun removeHistoryRecord(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            historyDb.removeVideoRecord(id)
            withContext(Dispatchers.Main) {
                items = items.map {
                    if (it.id == id || it.urlCd == id) {
                        it.copy(downloaded = false, deletedBefore = false, ignored = false)
                    } else it
                }
                showToast("已移除记录（可再次下载）")
            }
            refreshHistoryState()
        }
    }

    // ── Downloads ──

    private suspend fun performDownload(
        client: OkHttpClient,
        item: MediaItem,
        onProgress: suspend (percent: Int, bytesPerSec: Long) -> Unit,
    ) {
        val app = getApplication<Application>()
        val resolver = app.contentResolver

        val path = item.url.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "mp4").lowercase().take(4).ifEmpty { "mp4" }
        val fileName = "${FormatUtils.sanitizeFileName(item.id)}.$ext"
        val tmpDir = app.getExternalFilesDir(null) ?: app.cacheDir
        val tmpFile = File(tmpDir, "$fileName.part")

        try {
            // 1. Multi-threaded download into app storage (fast, random-write friendly).
            MultiThreadDownloader.downloadToFile(client, item.url, tmpFile) { prog ->
                onProgress(prog.percent, prog.bytesPerSec)
            }

            // 2. Publish to MediaStore (simple sequential copy on flash takes <0.5s, zero partial orphans).
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, if (ext == "mov") "video/quicktime" else "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/TwDownloader")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("创建文件失败")

            try {
                val outputStream = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("无法打开输出流")
                outputStream.use { output ->
                    tmpFile.inputStream().use { input ->
                        val buffer = ByteArray(256 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    resolver.update(uri, ready, null, null)
                }
            } catch (e: Exception) {
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                throw e
            }

            historyDb.recordVideoStatus(
                videoId = item.id,
                status = VideoStatus.DOWNLOADED,
                title = item.title,
                thumbnail = item.thumbnail,
                url = item.url,
                tweetUrl = item.tweetUrl,
                tweetAccount = item.tweetAccount,
                authorUrl = item.authorUrl,
                urlCd = item.urlCd,
                filePath = uri.toString(),
                duration = item.duration,
                pv = item.pv,
                favorite = item.favorite,
                postedAt = item.postedAt,
            )
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private suspend fun markDownloaded(item: MediaItem) {
        withContext(Dispatchers.Main) {
            items = items.map {
                if (it.id == item.id) it.copy(downloaded = true, deletedBefore = false) else it
            }
            downloadedIds = downloadedIds + item.id
        }
    }

    private suspend fun clearDownloadUi(ids: Collection<String>) {
        withContext(NonCancellable + Dispatchers.Main) {
            downloadingIds = downloadingIds - ids
            downloadProgressMap = downloadProgressMap - ids
            downloadSpeedMap = downloadSpeedMap - ids
        }
    }

    fun downloadSelected() {
        if (downloading) {
            downloadJob?.cancel()
            viewModelScope.launch {
                downloading = false
                downloadingIds = emptySet()
                downloadProgressMap = emptyMap()
                downloadSpeedMap = emptyMap()
            }
            cancelNotification(TwApp.NOTIFICATION_DOWNLOAD_BATCH)
            showToast("已停止批量下载")
            return
        }
        val selected = items.filter { it.id in selectedIds && (!it.downloaded || it.deletedBefore) }
        if (selected.isEmpty()) {
            showToast("所选视频均已下载")
            return
        }

        downloading = true
        val total = selected.size
        downloadingIds = downloadingIds + selected.map { it.id }

        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            val client = repo.buildDownloadClient()
            val completedCount = java.util.concurrent.atomic.AtomicInteger(0)
            val failedCount = java.util.concurrent.atomic.AtomicInteger(0)
            val videoSem = Semaphore(2) // 2 videos x 4-8 range threads
            var lastNotifMs = 0L

            try {
                coroutineScope {
                    selected.map { item ->
                        async {
                            videoSem.withPermit {
                                try {
                                    performDownload(client, item) { pct, speed ->
                                        withContext(Dispatchers.Main) {
                                            downloadProgressMap = downloadProgressMap + (item.id to pct)
                                            downloadSpeedMap = downloadSpeedMap + (item.id to speed)
                                        }
                                        val now = System.currentTimeMillis()
                                        if (now - lastNotifMs > 1000L) {
                                            lastNotifMs = now
                                            val done = completedCount.get() + failedCount.get()
                                            updateBatchNotification((done + 1).coerceAtMost(total), total, pct)
                                        }
                                    }
                                    completedCount.incrementAndGet()
                                    markDownloaded(item)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                    failedCount.incrementAndGet()
                                } finally {
                                    clearDownloadUi(listOf(item.id))
                                }
                            }
                        }
                    }.awaitAll()
                }

                val completed = completedCount.get()
                val failed = failedCount.get()
                withContext(NonCancellable + Dispatchers.Main) {
                    downloading = false
                    selectedIds = emptySet()
                    selectMode = false
                    val msg = if (failed == 0) "下载完成 ($completed 个)" else "下载完成 ($completed 成功, $failed 失败)"
                    showToast(msg)
                }
                showCompletionNotification(
                    TwApp.NOTIFICATION_DOWNLOAD_BATCH,
                    if (failed == 0) "下载完成 ($completed 个文件)" else "下载完成 ($completed 成功, $failed 失败)",
                )
                refreshHistoryState()
                loadLocalVideos()
            } finally {
                withContext(NonCancellable + Dispatchers.Main) {
                    downloading = false
                    downloadingIds = emptySet()
                    downloadProgressMap = emptyMap()
                    downloadSpeedMap = emptyMap()
                }
            }
        }
    }

    fun downloadSingle(entry: VideoEntry) {
        if (entry.id.isEmpty() || entry.src.isEmpty() || entry.isLocal) return

        // Tap while downloading cancels this item's download.
        singleDownloadJobs[entry.id]?.let { job ->
            job.cancel()
            singleDownloadJobs.remove(entry.id)
            showToast("已取消下载")
            return
        }

        val existingItem = items.find { it.id == entry.id }
        val isDeletedBefore = existingItem?.deletedBefore == true
        if (entry.id in downloadingIds) return
        if ((entry.id in downloadedIds || existingItem?.downloaded == true) && !isDeletedBefore) return

        val targetItem = existingItem ?: MediaItem(
            id = entry.id,
            url = entry.src,
            thumbnail = entry.poster,
            title = entry.title,
            duration = entry.durationSec,
            favorite = entry.favorite,
            pv = entry.pv,
            commentCount = entry.commentCount,
            postedAt = entry.postedAt,
            tweetUrl = entry.tweetUrl,
            tweetAccount = entry.tweetAccount,
            authorUrl = entry.authorUrl,
            urlCd = entry.urlCd,
        )

        downloadingIds = downloadingIds + targetItem.id
        downloadProgressMap = downloadProgressMap + (targetItem.id to 0)

        val job = viewModelScope.launch(Dispatchers.IO) {
            val client = repo.buildDownloadClient()
            val notifId = TwApp.NOTIFICATION_DOWNLOAD_SINGLE + targetItem.id.hashCode()
            var lastNotifMs = 0L
            try {
                updateSingleNotification(notifId, targetItem.title, 0)
                performDownload(client, targetItem) { pct, speed ->
                    withContext(Dispatchers.Main) {
                        downloadProgressMap = downloadProgressMap + (targetItem.id to pct)
                        downloadSpeedMap = downloadSpeedMap + (targetItem.id to speed)
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastNotifMs > 1000L) {
                        lastNotifMs = now
                        updateSingleNotification(notifId, targetItem.title, pct)
                    }
                }
                markDownloaded(targetItem)
                withContext(NonCancellable + Dispatchers.Main) {
                    showToast("下载完成：${targetItem.title.take(24)}")
                }
                showCompletionNotification(notifId, "下载完成: ${targetItem.title.take(30)}")
                refreshHistoryState()
                loadLocalVideos()
            } catch (ce: CancellationException) {
                cancelNotification(notifId)
                throw ce
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.Main) {
                    showToast("下载失败：${e.message ?: "请检查网络或代理"}")
                }
                showCompletionNotification(notifId, "下载失败: ${targetItem.title.take(30)}")
            } finally {
                clearDownloadUi(listOf(targetItem.id))
                withContext(NonCancellable + Dispatchers.Main) {
                    singleDownloadJobs.remove(targetItem.id)
                }
            }
        }
        singleDownloadJobs[targetItem.id] = job
    }

    // ── Local videos ──

    fun loadLocalVideos() {
        viewModelScope.launch {
            localLoading = true
            try {
                val list = localRepo.listLocalVideos()
                localItems = list
                localSelectedIds = localSelectedIds.intersect(list.mapTo(mutableSetOf()) { it.id })
                generateMissingLocalThumbs(list)
            } finally {
                localLoading = false
            }
        }
    }

    private fun generateMissingLocalThumbs(list: List<LocalMediaItem>) {
        viewModelScope.launch(Dispatchers.IO) {
            val sem = Semaphore(3)
            list.map { item ->
                async {
                    if (item.coverPath != null) return@async
                    sem.withPermit {
                        val path = localRepo.ensureVideoThumbnail(item) ?: return@withPermit
                        withContext(Dispatchers.Main) {
                            localThumbOverrides = localThumbOverrides + (item.id to path)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    fun updateLocalSearch(q: String) {
        localSearchQuery = q
    }

    fun updateLocalSort(sort: LocalSort) {
        localSort = sort
    }

    fun toggleLocalSelectMode() {
        localSelectMode = !localSelectMode
        if (!localSelectMode) localSelectedIds = emptySet()
    }

    fun toggleLocalSelect(id: String) {
        localSelectedIds = if (id in localSelectedIds) localSelectedIds - id else localSelectedIds + id
        if (localSelectedIds.isNotEmpty() && !localSelectMode) localSelectMode = true
    }

    fun toggleLocalSelectAll() {
        val all = visibleLocalItems.map { it.id }.toSet()
        localSelectedIds = if (all.isNotEmpty() && all.all { it in localSelectedIds }) {
            localSelectedIds - all
        } else {
            localSelectedIds + all
        }
    }

    fun clearLocalSelection() {
        localSelectedIds = emptySet()
        localSelectMode = false
    }

    fun deleteLocalItems(targets: List<LocalMediaItem>) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            var deleted = 0
            var failed = 0
            for (item in targets) {
                when (val outcome = localRepo.deleteLocalVideo(item)) {
                    is LocalMediaRepository.DeleteOutcome.Success -> deleted++
                    is LocalMediaRepository.DeleteOutcome.NeedPermission -> {
                        pendingDeleteItem = item
                        pendingDeleteSender = outcome.intentSender
                        break
                    }
                    is LocalMediaRepository.DeleteOutcome.Failed -> failed++
                }
            }
            if (deleted > 0 || failed > 0) {
                showToast(
                    if (failed == 0) "已删除 $deleted 个本地视频"
                    else "删除成功 $deleted，失败 $failed"
                )
            }
            localSelectedIds = emptySet()
            localSelectMode = false
            loadLocalVideos()
            refreshHistoryState()
            refreshItemsMetadataFromDb()
        }
    }

    fun onPendingDeleteResolved(approved: Boolean) {
        val item = pendingDeleteItem
        pendingDeleteItem = null
        pendingDeleteSender = null
        if (approved && item != null) {
            viewModelScope.launch(Dispatchers.IO) {
                localRepo.cleanupAfterDelete(item)
                withContext(Dispatchers.Main) {
                    showToast("已删除 ${item.title.take(24)}")
                    loadLocalVideos()
                    refreshHistoryState()
                    refreshItemsMetadataFromDb()
                }
            }
        }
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

    fun updateShowSettings(show: Boolean) {
        showSettings = show
    }

    fun clearAppCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            VideoCacheManager.clearCache(app)
            val cacheDir = app.cacheDir
            cacheDir.listFiles()?.forEach { child ->
                if (child.name != "video_cache") child.deleteRecursively()
            }
            withContext(Dispatchers.Main) {
                showToast("缓存已清除")
            }
        }
    }

    fun dismissUpdateDialog() {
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
                    client.newCall(request).execute().use { response ->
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
        viewModelScope.launch(Dispatchers.IO) {
            updateDownloading = true
            updateProgress = 0
            try {
                val app = getApplication<Application>()
                val client = repo.buildClient()
                val request = Request.Builder().url(latestApkUrl).get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw Exception("HTTP ${response.code}")
                    val body = response.body ?: throw Exception("下载失败")
                    val totalBytes = body.contentLength()
                    var downloadedBytes = 0L
                    val fileName = "X下载器-$latestVersion.apk"
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                    }
                    val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw Exception("创建文件失败")
                    app.contentResolver.openOutputStream(uri)?.use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(16 * 1024)
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                if (totalBytes > 0L) {
                                    val pct = ((downloadedBytes * 100L) / totalBytes).toInt()
                                    withContext(Dispatchers.Main) { updateProgress = pct }
                                }
                            }
                        }
                    } ?: throw Exception("无法打开输出流")
                    withContext(Dispatchers.Main) {
                        updateProgress = 100
                        showUpdateDialog = false
                        showToast("更新包已下载: $fileName")
                    }
                    showCompletionNotification(TwApp.NOTIFICATION_DOWNLOAD_SINGLE, "更新包已下载: $fileName")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    updateError = e.message ?: "下载失败"
                }
            } finally {
                withContext(Dispatchers.Main) { updateDownloading = false }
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
