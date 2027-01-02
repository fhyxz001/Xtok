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
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import coil.imageLoader
import com.tw.downloader.TwApp
import com.tw.downloader.data.download.DownloadStore
import com.tw.downloader.data.download.XTOK_NAS_SOURCE
import com.tw.downloader.data.local.HistorySnapshot
import com.tw.downloader.data.model.*
import com.tw.downloader.data.nas.NasDownloadTask
import com.tw.downloader.data.nas.SyncKind
import com.tw.downloader.data.network.readResponse
import com.tw.downloader.data.player.VideoCacheManager
import com.tw.downloader.data.repository.DiscoverySource
import com.tw.downloader.data.repository.LATER
import com.tw.downloader.data.repository.LocalMediaRepository
import com.tw.downloader.data.repository.NasFeed
import com.tw.downloader.data.repository.authorData
import com.tw.downloader.data.repository.deleteVideos
import com.tw.downloader.data.repository.sharedData
import com.tw.downloader.data.repository.sharedId
import com.tw.downloader.data.update.AppUpdater
import com.tw.downloader.data.update.MIRROR_CUSTOM
import com.tw.downloader.data.update.MirrorSelection
import com.tw.downloader.data.update.ReleaseInfo
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request

internal class ActionNotice(val message: String, val label: String, val action: () -> Unit)
internal enum class LocalFilter(val label: String) {
    ALL("全部"), DOWNLOADED("已下载"), UNFINISHED("未看完"), LIKED("喜欢"), RECENT("近 7 天"), LARGE("大于 100 MB")
}
internal enum class DownloadTab { TASKS, COMPLETED, FAILED, DELETED }
internal enum class DownloadStage(val action: String) {
    NEW("下载到手机"), WAITING("暂停下载"), DOWNLOADING("暂停下载"), PAUSED("继续下载"), FAILED("重试下载"), SAVED("查看文件")
}
internal data class DownloadState(val stage: DownloadStage, val label: String)

@androidx.annotation.OptIn(UnstableApi::class)
class WaterfallViewModel(app: Application) : AndroidViewModel(app) {
    private val tw = app as TwApp
    val repo = tw.repo
    internal val recommendations = tw.recommendations
    internal val folders = tw.folders
    internal val library = tw.library
    internal val catalog = tw.catalog
    internal val center = tw.downloadCenter
    internal val downloads = center.queue
    internal val nasDownloads = tw.nasDownloads
    internal val nasMedia = tw.nasMedia
    internal val sync = tw.sync
    internal val nasLibrary = NasRemoteLibrary(viewModelScope, nasDownloads, nasMedia, ::showToast)
    private val nasFeed = NasFeed(nasDownloads, nasMedia)
    var localFolder by mutableStateOf<String?>(null)
        private set
    var unavailableFolders by mutableStateOf(emptySet<String>())
        private set
    internal var completedDownloads by mutableStateOf(emptyList<HistoryRecord>())
        private set
    private val historyDb = repo.historyDb
    private val localRepo = LocalMediaRepository(app, historyDb)

    private val json = Json { ignoreUnknownKeys = true }
    private val notificationManager by lazy {
        app.getSystemService(NotificationManager::class.java)
    }

    // ── Remote feed state ──
    private var history by mutableStateOf(HistorySnapshot())
    internal val discovery = DiscoverySession(
        scope = viewModelScope,
        // Without a proxy on the phone, the NAS loads the list; anything it cannot do is loaded directly.
        fetchClips = { board, offset, sort -> nasFeed.clips(board, offset, sort) ?: repo.twiClip.load(board, offset, sort) },
        fetchIdols = { board, limit, cursor, seed -> nasFeed.idols(board, limit, cursor, seed) ?: repo.twiIdol.load(board, limit, cursor, seed) },
        resolveClipTweet = repo.twiClip::resolveTweet,
        fetchSfmCompile = { board, page -> nasFeed.sfmCompile(page) ?: repo.sfmCompile.load(board, page) },
    )
    internal fun withHistory(item: MediaItem) = history.enrich(item)
    private suspend fun fetchPage(query: FeedQuery, page: Int): WaterfallPage {
        val privateAtStart = playbackHistory.incognito
        val loaded = nasFeed.waterfall(query.range, page, query.perPage, query.category, query.sort)
            ?: repo.fetchMedia(query.range, page, query.perPage, query.category, query.sort)
        return loaded.also { result ->
            if (!privateAtStart && !playbackHistory.incognito) index(result.items)
        }
    }

    private val feed: FeedPager = FeedPager(
        scope = viewModelScope,
        fetch = ::fetchPage,
        visibleCount = { if (searchQuery.isBlank()) visibleItems.size else items.size },
        onRefreshFailed = { showToast("刷新失败，保留原列表：$it") },
    )
    val items: List<MediaItem> by derivedStateOf { feed.items.map(history::enrich) }
    val loading get() = feed.loading
    val loadingMore get() = feed.loadingMore
    val loadError get() = feed.loadError
    val loadMoreError get() = feed.loadMoreError
    val hasNext get() = feed.hasNext
    private val perPage = DEFAULT_FEED_PAGE_SIZE

    // Channel tabs & filters
    var currentRange by mutableStateOf(repo.getSavedRange())
        private set
    internal var filters by mutableStateOf(FeedFilters(sort = repo.getSavedSort(),
        minDuration = repo.getSavedMinDuration(), onlyUndownloaded = repo.getSavedOnlyUndownloaded(),
        seenFilter = repo.seenFilter(), seenPeriod = repo.seenPeriod()))
        private set
    internal val playbackStore = (app as TwApp).playbackStore
    internal val playbackHistory = playbackStore.history

    private val homeHidden by derivedStateOf { playbackHistory.hiddenIds(SeenFilter.WATCHED, SeenPeriod.WEEK) }
    private val homeFeeds = listOf(FeedRange.DAILY, FeedRange.FOR_YOU).associateWith { range ->
        HomeFeed(range, viewModelScope, ::fetchPage, { perPage }, ::withHistory, recommendations::rank,
            { homeHidden }, { if (homeRange == range) showToast("刷新失败，保留原列表：$it") })
    }
    private var homeRange by mutableStateOf(FeedRange.FOR_YOU)
    internal val home: HomeFeed get() = homeFeeds.getValue(homeRange)
    internal fun chooseHome(range: FeedRange) {
        if (range !in homeFeeds || range == homeRange) return
        homeRange = range
        home.ensureLoaded()
    }
    private var discoveryOpened = false
    internal fun ensureDiscovery() {
        if (!discoveryOpened) {
            discoveryOpened = true
            if (!playbackHistory.incognito) discovery.restore(repo.discoverySelection())
            viewModelScope.launch {
                snapshotFlow { discovery.selection }.collect { selection ->
                    if (!playbackHistory.incognito) repo.saveDiscoverySelection(selection)
                }
            }
        }
        if (discovery.source == DiscoverySource.PEKTINO && !feed.initialized) loadData()
    }

    internal val discoveryList: List<MediaItem> by derivedStateOf {
        when (discovery.source) {
            DiscoverySource.PEKTINO -> return@derivedStateOf unsearchedItems
            DiscoverySource.TWI_CLIP -> discovery.clips?.items.orEmpty().map { it.toMediaItem() }
            DiscoverySource.TWI_IDOL -> discovery.idols
            DiscoverySource.SFM_COMPILE -> discovery.sfmItems
        }.map(::withHistory).filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
    }
    internal val onlineItems by derivedStateOf { items + homeFeeds.values.flatMap { it.items } }
    internal fun findOnline(entry: VideoEntry): MediaItem? =
        onlineItems.firstOrNull { it.id == entry.id && it.url == entry.src }
            ?: discovery.findMediaItem(entry.id, entry.src)?.let(::withHistory)

    fun setIncognito(enabled: Boolean) {
        prefetchJob?.cancel()
        discovery.close()
        homeFeeds.values.forEach { it.timeline.reset() }
        searchQuery = ""
        localSearchQuery = ""
        playbackStore.setIncognito(enabled)
    }

    suspend fun localSource(id: String, alias: String) = localRepo.downloadedSource(id, alias)

    /** Where to play an online video from: the phone, then the copy on the NAS, then the NAS relay. Null: the original address. */
    internal suspend fun playbackSource(entry: VideoEntry): String? =
        localSource(entry.id, entry.urlCd) ?: nasMedia.source(entry)

    internal fun sourceLabel(uri: String): String = when {
        uri.startsWith("http") && "/api/xtok/relay" in uri -> "NAS 中转"
        uri.startsWith("http") && "/api/xtok/" in uri -> "NAS 播放"
        uri.startsWith("http") -> ""
        else -> "本地播放"
    }

    /** The player is about to fall back to the original address. Returns what to tell the user. */
    internal fun sourceFailed(uri: String): String {
        if (!uri.startsWith("http")) return "本地文件无法播放，已切换到在线"
        nasMedia.playbackFailed()
        return "NAS 暂时无法播放，已切换到在线"
    }

    var searchQuery by mutableStateOf("")
        private set

    // Selection & downloads
    var selectMode by mutableStateOf(false)
        private set
    var selectedIds by mutableStateOf(emptySet<String>())
        private set
    private val downloadStore = DownloadStore(app, repo)
    internal var downloadTab by mutableStateOf(DownloadTab.TASKS)
    internal var openDownloads by mutableStateOf(false)
    internal var nasDownloadTab by mutableStateOf(false)
    internal var nasDownloadFocus by mutableStateOf<String?>(null)
    private var watchedNasDownloads by mutableStateOf(emptyMap<String, Int>())
    internal var downloadFocus by mutableStateOf<String?>(null)
    internal fun showDownloads(tab: DownloadTab, id: String? = null) {
        nasDownloadTab = false
        nasDownloadFocus = null
        downloadTab = tab
        downloadFocus = id
        openDownloads = true
    }

    internal fun downloadState(id: String, alias: String): DownloadState {
        if (isDownloaded(id, alias)) return DownloadState(DownloadStage.SAVED, "已下载")
        val task = downloads.taskFor(id, alias) ?: return DownloadState(DownloadStage.NEW, "到手机")
        return when {
            task.failure.isNotBlank() -> DownloadState(DownloadStage.FAILED, "重试")
            task.paused -> DownloadState(DownloadStage.PAUSED, "继续")
            !downloads.online -> DownloadState(DownloadStage.WAITING, if (center.wifiOnly) "等 Wi-Fi" else "等网络")
            !downloads.running(task.id) -> DownloadState(DownloadStage.WAITING, "排队中")
            else -> DownloadState(DownloadStage.DOWNLOADING, "${downloads.info(task).percent.coerceIn(0, 100)}%")
        }
    }
    internal fun downloadBadge(item: MediaItem): String? {
        val state = downloadState(item.id, item.urlCd)
        return when (state.stage) {
            DownloadStage.NEW -> if (nasMedia.has(item.id)) "NAS 已有" else null
            DownloadStage.PAUSED -> "已暂停"
            DownloadStage.FAILED -> "下载失败"
            DownloadStage.DOWNLOADING -> "下载 ${state.label}"
            else -> state.label
        }
    }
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
    internal var localFilter by mutableStateOf(LocalFilter.ALL)
        private set
    private var localNow by mutableStateOf(System.currentTimeMillis() / 1000L)
    var localSort by mutableStateOf(repo.localSort())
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
        VideoLikes(viewModelScope, store::load, { record, liked ->
            store.save(record, liked)
            val data = record.video.sharedData()
            val id = record.video.sharedId()
            if (data != null && id != null) sync.changed(SyncKind.LIKE, id, deleted = !liked, data = data)
            recommendations.signal(record.video, if (liked) 5 else -5)
            if (!liked) offerLikeUndo(record)
        }, ::showToast)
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
    internal var mirrorSelection by mutableStateOf(AppUpdater.loadSelection(app))
        private set
    var checkingUpdate by mutableStateOf(false)
        private set
    var updateError by mutableStateOf("")
        private set
    var updateDownloading by mutableStateOf(false)
        private set
    var updateProgress by mutableIntStateOf(0)
        private set
    var updateMirrorLabel by mutableStateOf("")
        private set
    var showUpdateDialog by mutableStateOf(false)
        private set
    internal var pendingRelease by mutableStateOf<ReleaseInfo?>(null)
        private set
    var pendingInstallApk by mutableStateOf<File?>(null)
        private set
    var needsInstallPermission by mutableStateOf(false)
        private set
    private var updateJob: Job? = null
    val currentVersionName: String = runCatching { AppUpdater.currentVersionName(app) }.getOrDefault("")
    val currentVersionCode: Long = runCatching { AppUpdater.currentVersionCode(app) }.getOrDefault(0L)

    internal var notice by mutableStateOf<ActionNotice?>(null)
        private set
    internal fun dismissNotice(value: ActionNotice) {
        if (notice === value) notice = null
    }
    private fun offerLikeUndo(record: LikeRecord) {
        notice = ActionNotice("已取消喜欢", "撤销") { likes.restoreLike(record) }
    }
    private fun downloadNotice(message: String, tab: DownloadTab, id: String? = null) {
        // A background transfer must not replace an undo the user is about to tap.
        if (notice?.label != "撤销") {
            val action = if (tab == DownloadTab.COMPLETED) "查看文件" else "查看任务"
            notice = ActionNotice(message, action) { showDownloads(tab, id) }
        }
    }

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

    private val hiddenIds by derivedStateOf { playbackHistory.hiddenIds(filters.seenFilter, filters.seenPeriod) }
    private val unsearchedItems: List<MediaItem> by derivedStateOf {
        val filtered = filters.applyTo(items, "", hiddenIds)
        when {
            currentRange != FeedRange.FOR_YOU -> filtered
            filters.sort == WaterfallSort.DEFAULT -> recommendations.rank(filtered)
            else -> filtered.filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
        }
    }

    val visibleItems: List<MediaItem> by derivedStateOf {
        if (searchQuery.isBlank()) unsearchedItems else unsearchedItems.filter { it.matchesDiscovery(searchQuery) }
    }

    fun refillIfNeeded(filtersChanged: Boolean = false) {
        if (searchQuery.isBlank() && !selectMode) feed.refill(filtersChanged)
    }

    private val localPlayOrder by derivedStateOf {
        if (playbackHistory.incognito) emptyMap() else playbackHistory.records
            .mapIndexed { index, record -> record.video.likeKey to index }.toMap()
    }
    private val unfinishedKeys by derivedStateOf {
        if (playbackHistory.incognito) emptySet() else playbackHistory.records
            .filter { it.resumeMs > 0 }.mapTo(hashSetOf()) { it.video.likeKey }
    }
    val visibleLocalItems by derivedStateOf {
        val filtered = localItems.filter { item ->
            (localFolder == null || item.folder == localFolder) &&
                matchesSearch(localSearchQuery, item.tweetAccount, item.title, item.displayName, item.id) &&
                when (localFilter) {
                    LocalFilter.ALL -> true
                    LocalFilter.DOWNLOADED -> item.hasDownloadRecord
                    LocalFilter.RECENT -> item.dateModifiedSec >= localNow - 7L * 86_400
                    LocalFilter.LARGE -> item.sizeBytes > 100L * 1024 * 1024
                    LocalFilter.LIKED -> likes.isLiked(item.toVideoEntry())
                    LocalFilter.UNFINISHED -> item.toVideoEntry().likeKey in unfinishedKeys
                }
        }
        when (localSort) {
            LocalSort.TIME_DESC -> filtered.sortedByDescending { it.dateModifiedSec }
            LocalSort.TIME_ASC -> filtered.sortedBy { it.dateModifiedSec }
            LocalSort.NAME_ASC -> filtered.sortedBy { it.title.lowercase() }
            LocalSort.NAME_DESC -> filtered.sortedByDescending { it.title.lowercase() }
            LocalSort.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
            LocalSort.SIZE_ASC -> filtered.sortedBy { it.sizeBytes }
            LocalSort.LONGEST -> filtered.sortedByDescending { it.durationSec ?: 0L }
            LocalSort.SHORTEST -> filtered.sortedBy { it.durationSec?.takeIf { seconds -> seconds > 0L } ?: Long.MAX_VALUE }
            LocalSort.LAST_PLAYED -> {
                val positions = localPlayOrder
                val keys = filtered.associate { it.uri to it.toVideoEntry().likeKey }
                filtered.sortedWith(compareBy<LocalMediaItem> { positions[keys.getValue(it.uri)] ?: Int.MAX_VALUE }
                    .thenByDescending { it.dateModifiedSec })
            }
        }
    }

    internal fun filterLocal(next: LocalFilter) {
        clearLocalSelection()
        localNow = System.currentTimeMillis() / 1000L
        localFilter = next
    }

    init {
        viewModelScope.launch {
            var last = downloads.completed
            snapshotFlow { downloads.completed }.collect { count ->
                if (count != last) {
                    last = count
                    downloadNotice("视频已保存到手机", DownloadTab.COMPLETED, downloads.lastCompletedId)
                    refreshHistoryState()
                    loadLocalVideos()
                }
            }
        }
        viewModelScope.launch {
            var previous = downloads.tasks
            snapshotFlow { downloads.tasks }.collect { current ->
                val queued = previous.filter { it.queued }.mapTo(hashSetOf()) { it.token }
                if (current.any { it.token in queued && it.failure.isNotBlank() }) {
                    downloadNotice("下载失败，可在下载中心重试", DownloadTab.FAILED)
                }
                previous = current
            }
        }
        viewModelScope.launch {
            snapshotFlow { sync.revision }.collect { if (it > 0) { likes.refresh(); refreshHistoryState() } }
        }
        refreshHistoryState()
        home.ensureLoaded()
    }

    // ── Proxy ──

    fun updateProxyConfig(newConfig: ProxyConfig) {
        if (proxyConfig == newConfig) return
        clearProbeResult()
        proxyConfig = newConfig
        repo.saveProxyConfig(newConfig)
        repo.refreshApi()
        if (loading || loadError.isNotEmpty()) loadData()
        homeFeeds.values.filter { it.pager.loading || it.pager.loadError.isNotEmpty() }.forEach { it.refresh() }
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
        if (range.isDiscover) filters = filters.copy(category = "")
        currentRange = range
        repo.saveRange(range)
        loadData()
    }

    internal fun applyFilters(next: FeedFilters) {
        if (filters == next) return
        // A category is a ranking API query; discovery channels use a separate feed without categories.
        val previous = filters.query(currentRange, perPage)
        if (currentRange.isDiscover && next.category.isNotEmpty()) {
            currentRange = FeedRange.DAILY
            repo.saveRange(currentRange)
        }
        val reload = previous != next.query(currentRange, perPage)
        filters = next
        repo.saveSort(next.sort)
        repo.saveMinDuration(next.minDuration)
        repo.saveOnlyUndownloaded(next.onlyUndownloaded)
        repo.saveSeenFilter(next.seenFilter, next.seenPeriod)
        if (reload) loadData() else {
            refillIfNeeded(filtersChanged = true)
        }
    }

    private fun index(items: List<MediaItem>) {
        viewModelScope.launch {
            try { catalog.index(items) } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Search cache must not prevent browsing. */ }
        }
    }

    fun updateSearchQuery(q: String) { searchQuery = q }

    fun loadData() {
        prefetchJob?.cancel()
        clearSelection()
        feed.refresh(filters.query(currentRange, perPage))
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
                    homeFeeds.values.forEach { it.pager.updateSource(item, info) }
                    if (!playbackHistory.incognito) index(onlineItems.filter { it.id == item.id }.distinctBy { it.id })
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
                completedDownloads = withContext(Dispatchers.IO) { historyDb.listHistory(VideoStatus.DOWNLOADED, Int.MAX_VALUE) }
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
        changeAuthor(handle, relation, note, offerUndo = true)
    }

    private fun changeAuthor(handle: String, relation: AuthorRelation, note: String, offerUndo: Boolean) {
        val clean = handle.trim().trimStart('@')
        if (clean.isEmpty()) return
        val previous = (follows + blocks).firstOrNull { it.handle.equals(clean, ignoreCase = true) }
        val oldRelation = previous?.let { AuthorRelation.fromKey(it.relation) } ?: AuthorRelation.NONE
        editHistory({ historyDb.setAuthorRelation(clean, relation, note) }) {
            val lower = historyDb.normalizeHandle(clean)
            sync.changed(SyncKind.AUTHOR, lower, deleted = relation == AuthorRelation.NONE, data = authorData(clean, relation))
            localItems = localItems.map {
                if (historyDb.normalizeHandle(it.tweetAccount) == lower) it.copy(authorRelation = relation) else it
            }
            val message = when (relation) {
                AuthorRelation.FOLLOW -> "已关注 @$clean"
                AuthorRelation.BLOCK -> "已屏蔽 @$clean"
                AuthorRelation.NONE -> if (oldRelation == AuthorRelation.BLOCK) "已解除屏蔽 @$clean" else "已取消关注 @$clean"
            }
            if (offerUndo && oldRelation != relation) {
                notice = ActionNotice(message, "撤销") {
                    changeAuthor(previous?.displayHandle ?: clean, oldRelation, previous?.note.orEmpty(), offerUndo = false)
                }
            } else showToast(if (offerUndo) message else "已撤销")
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
            recommendations.signal(item.toVideoEntry(), if (nextIgnored) -10 else 10)
            if (nextIgnored) selectedIds = selectedIds - item.id
            if (nextIgnored) {
                notice = ActionNotice("已隐藏此视频", "撤销") { toggleIgnore(item.copy(ignored = true)) }
            } else showToast("已恢复显示")
        }
    }

    internal fun restoreIgnored(record: HistoryRecord) {
        editHistory({ historyDb.restoreIgnored(record.id, record.urlCd) }) { showToast("已恢复显示") }
    }

    fun removeHistoryRecord(id: String) {
        editHistory({ check(historyDb.removeVideoRecord(id)) { "记录不存在" } }) {
            showToast("已移除记录（可再次下载）")
        }
    }

    // ── Downloads ──

    internal fun withStorageAccess(action: () -> Unit) {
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
        downloadVideos(visibleItems.filter { it.id in selectedIds }.map { it.toVideoEntry() })
        clearSelection()
    }

    /** Set to open "My NAS" from any screen; the navigation host clears it. */
    internal var openNasSetup by mutableStateOf(false)

    internal fun showNasDownloads(id: String? = null) {
        nasDownloadFocus = id
        nasDownloadTab = true
        openDownloads = true
    }

    internal fun canUseNas(entry: VideoEntry) = nasDownloads.accepts(entry)
    internal fun prefersNas(entry: VideoEntry) = nasDownloads.preferred && nasDownloads.accepts(entry)

    /** Short label for the download button while the NAS is the default destination. */
    internal fun nasLabel(entry: VideoEntry): String = when (nasDownloads.tasks.firstOrNull { it.id == entry.id }?.status) {
        "pending", "running" -> "NAS 下载中"
        else -> if (nasMedia.has(entry.id)) "NAS 已有" else "到 NAS"
    }

    private fun nasDownloadNotice(task: NasDownloadTask) {
        if (notice?.label == "撤销") return
        val message = when (task.status) {
            "success" -> "视频已保存到 NAS"
            "failed" -> task.error.takeIf { it.isNotBlank() }?.let { "NAS 下载失败：$it" } ?: "NAS 下载失败"
            else -> "已交给 NAS 下载"
        }
        val version = nasDownloads.connectionVersion
        notice = ActionNotice(message, if (task.playable) "查看文件" else "查看任务") {
            showNasDownloads(task.id.takeIf { version == nasDownloads.connectionVersion })
        }
    }

    /**
     * Runs while the app is visible. Polls only while this session has tasks in progress; [refresh] is false
     * while the task page is open, because that page already does it.
     */
    internal suspend fun watchNasDownloadCompletions(refresh: Boolean) = coroutineScope {
        launch { nasDownloads.refreshCapabilities() }
        launch { sync.keepFresh() }
        launch { markExisting() }
        launch { snapshotFlow { sync.received }.collect { if (it > 0) announceInbox(it) } }
        while (true) {
            snapshotFlow { watchedNasDownloads.isNotEmpty() }.first { it }
            val version = nasDownloads.connectionVersion
            watchedNasDownloads = watchedNasDownloads.filterValues { it == version }
            if (watchedNasDownloads.isEmpty()) continue
            if (refresh) nasDownloads.refresh()
            if (version == nasDownloads.connectionVersion) {
                val terminal = nasDownloads.tasks.filter { watchedNasDownloads[it.id] == version && !it.active }
                val gone = if (nasDownloads.error.isEmpty()) {
                    watchedNasDownloads.keys.filter { watchedNasDownloads[it] == version && nasDownloads.ended(it) }
                } else emptyList()
                watchedNasDownloads = watchedNasDownloads - terminal.map { it.id }.toSet() - gone.toSet()
                terminal.filter { it.status == "success" }.forEach { nasMedia.saved(it.id, it.mediaKey) }
                if (terminal.size > 1) {
                    val saved = terminal.count { it.status == "success" }
                    val failed = terminal.count { it.status == "failed" }
                    val canceled = terminal.count { it.status == "canceled" }
                    val summary = listOfNotNull(
                        if (saved > 0) "$saved 个视频已保存到 NAS" else null,
                        if (failed > 0) "$failed 个失败" else null,
                        if (canceled > 0) "$canceled 个已取消" else null,
                    ).joinToString("，")
                    if (summary.isNotEmpty()) offerNasTasks(summary)
                } else terminal.firstOrNull { it.status != "canceled" }?.let(::nasDownloadNotice)
            }
            delay(if (nasDownloads.error.isEmpty()) 1_500L else 12_000L)
        }
    }

    private fun offerNasTasks(message: String) {
        if (notice?.label != "撤销") notice = ActionNotice(message, "查看任务") { showNasDownloads() }
    }

    private fun announceInbox(count: Int) {
        sync.clearReceived()
        showToast("收到 $count 个网页发来的视频，在「我 → 稍后再看」")
    }

    /** Looks up what is on screen or about to be, so covers can say so and playback can prefer the copy. */
    private suspend fun markExisting() {
        snapshotFlow { Triple(nasDownloads.connectionVersion, nasDownloads.capabilities, (discoveryList + home.items).map { it.id }) }
            .collectLatest { (_, _, ids) ->
                delay(400)
                nasMedia.lookUp(ids)
            }
    }

    internal fun downloadOnNas(entry: VideoEntry) {
        if (!nasDownloads.connected) { openNasSetup = true; return }
        viewModelScope.launch {
            try {
                val version = nasDownloads.connectionVersion
                val task = nasDownloads.submit(entry) ?: return@launch
                if (version != nasDownloads.connectionVersion) return@launch
                if (task.active) watchedNasDownloads = watchedNasDownloads + (task.id to version)
                if (task.status == "success") nasMedia.saved(task.id, task.mediaKey)
                nasDownloadNotice(task)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(nasDownloads.userMessage(e))
            }
        }
    }

    var pushingToNas by mutableStateOf(false)
        private set

    /** Likes, history, watch later and selections. Local files and NAS files in the list are skipped. */
    internal fun pushToNas(videos: List<VideoEntry>) {
        if (!nasDownloads.connected) { openNasSetup = true; return }
        if (pushingToNas) return showToast("正在推送上一批视频，请稍候")
        pushingToNas = true
        viewModelScope.launch {
            try {
                val version = nasDownloads.connectionVersion
                val result = nasDownloads.push(videos)
                if (version == nasDownloads.connectionVersion) {
                    watchedNasDownloads = watchedNasDownloads + result.queued.associateWith { version }
                }
                if (result.queued.isNotEmpty()) offerNasTasks(result.summary) else showToast(result.summary)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(nasDownloads.userMessage(e))
            } finally {
                pushingToNas = false
            }
        }
    }

    internal fun pushSelectedToNas() {
        pushToNas(visibleItems.filter { it.id in selectedIds }.map { it.toVideoEntry() })
        clearSelection()
    }

    // ── Watch later ──

    internal val laterVideos: List<VideoEntry> get() = library.state[LATER]?.videos.orEmpty().asReversed()
    internal fun inLater(entry: VideoEntry) = library.state[LATER]?.contains(entry) == true
    internal fun toggleLater(entry: VideoEntry) {
        val saved = inLater(entry)
        library.toggle(LATER, entry)
        showToast(if (saved) "已从稍后再看移除" else "已加入稍后再看")
    }
    internal fun downloadToPhone(entry: VideoEntry) {
        if (isDownloaded(entry.id, entry.urlCd)) {
            val record = completedDownloads.firstOrNull { it.id == entry.id ||
                (entry.urlCd.isNotBlank() && (it.urlCd == entry.urlCd || it.id == entry.urlCd)) }
            showDownloads(DownloadTab.COMPLETED, record?.id ?: entry.id)
            return
        }
        val task = downloads.taskFor(entry.id, entry.urlCd)
        when {
            task == null -> downloadVideos(listOf(entry))
            task.queued -> downloads.pause(task.id)
            else -> downloads.resume(task.id)
        }
    }

    fun downloadVideos(videos: List<VideoEntry>) {
        val candidates = downloadCandidates(videos, onlineItems, ::isDownloaded)
        if (candidates.isEmpty()) return showToast("没有需要下载的在线视频")
        val folder = folders.destination
        val learn = recommendations.enabled && !playbackHistory.incognito
        val start: () -> Unit = {
            val job = downloads.enqueue(candidates, folder, learn) { count ->
                if (count == 0) {
                    showToast("没有新的下载任务，视频可能已在队列中")
                } else {
                    val skipped = videos.size - count
                    val detail = if (skipped > 0) "，已跳过 $skipped 个" else ""
                    downloadNotice("已提交 $count 个手机下载任务$detail", DownloadTab.TASKS)
                }
            }
            viewModelScope.launch {
                job.join()
                if (downloads.error.isNotEmpty()) showToast(downloads.error)
            }
        }
        if (folder.isEmpty()) withStorageAccess(start) else start()
    }

    fun filterFolder(key: String?) {
        clearLocalSelection()
        localFolder = key
        updateLocalSearch("")
    }

    fun addFolder(uri: Uri, saveHere: Boolean) {
        try {
            folders.add(uri, saveHere)
            loadLocalVideos()
        } catch (_: Exception) { showToast("无法保留目录权限，请重新选择可访问的文件夹") }
    }

    fun removeFolder(key: String) {
        if (downloads.tasks.any { it.folder == key }) return showToast("该目录还有未完成任务，请先完成或取消下载")
        if (localFolder == key) filterFolder(null)
        folders.remove(key)
        loadLocalVideos()
    }

    // ── Local videos ──

    fun loadLocalVideos() {
        localLoadJob?.cancel()
        thumbJob?.cancel()
        localLoadJob = viewModelScope.launch {
            localLoading = true
            localError = ""
            try {
                val (list, unavailable) = localRepo.listLocalVideos()
                unavailableFolders = unavailable
                if (unavailable.isNotEmpty()) localError = "有目录无法访问，请重新授权"
                localNow = System.currentTimeMillis() / 1000L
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
        repo.saveLocalSort(sort)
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
        val delete = {
            viewModelScope.launch {
                deleting = true
                try {
                    val result = deleteVideos(targets, localRepo::deleteLocalVideo) { sender ->
                        val reply = CompletableDeferred<Boolean>()
                        permissionResult = reply
                        pendingDeleteSender = sender
                        reply.await()
                    }
                    playbackHistory.removeDeletedFiles(result.deleted)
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
            Unit
        }
        if (targets.any { it.folder.isEmpty() }) withStorageAccess(delete) else delete()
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

    fun updatePlayerPrefs(next: PlayerPrefs) {
        if (playerPrefs.wifiOnly != next.wifiOnly) prefetchJob?.cancel()
        playerPrefs = next
        repo.savePlayerPrefs(next)
    }

    fun togglePlayerMuted() = updatePlayerPrefs(playerPrefs.copy(muted = !playerPrefs.muted))

    fun setPlayerRate(rate: Float) = updatePlayerPrefs(
        playerPrefs.copy(playbackRate = if (rate in PLAYBACK_SPEEDS) rate else 1f),
    )

    // ── Video prefetch & cache ──

    fun stopPrefetch() { prefetchJob?.cancel() }

    fun prefetchVideos(videos: List<VideoEntry>, nasFactory: DataSource.Factory? = null) {
        val previous = prefetchJob
        previous?.cancel()
        if (clearingCache || playbackHistory.incognito) return
        // Without a proxy the original addresses do not answer; the NAS relays only what is actually opened.
        if (nasFactory == null && nasMedia.relaying()) return
        // Files on the NAS are opened with a signed link and are fast enough without a head start.
        val targets = videos.filterNot { it.isLocal || it.provider == XTOK_NAS_SOURCE || (!it.isNas && isDownloaded(it.id, it.urlCd)) }
        if (targets.isEmpty()) return
        val app = getApplication<Application>()
        val client = repo.getPlaybackClient()
        val wifiOnly = playerPrefs.wifiOnly
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            try {
                VideoCacheManager.prefetchHeads(app, client, targets, wifiOnly, nasFactory)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Cache and network probes are optional, never fail the player for them.
            }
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
                discovery.close()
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

    fun selectUpdateMirror(mode: String, customUrl: String = mirrorSelection.customUrl): Boolean {
        val next = if (mode == MIRROR_CUSTOM) {
            val normalized = AppUpdater.normalizeCustomMirror(customUrl) ?: return false
            MirrorSelection(mode = MIRROR_CUSTOM, customUrl = normalized)
        } else {
            MirrorSelection(mode = mode, customUrl = mirrorSelection.customUrl)
        }
        mirrorSelection = next
        AppUpdater.saveSelection(getApplication(), next)
        return true
    }

    fun dismissUpdateDialog() {
        if (updateDownloading) return
        showUpdateDialog = false
        updateError = ""
        needsInstallPermission = false
    }

    fun cancelUpdateDownload() {
        updateJob?.cancel()
        updateJob = null
        updateDownloading = false
        updateProgress = 0
        updateMirrorLabel = ""
        updateError = ""
    }

    fun checkUpdate() {
        if (checkingUpdate || updateDownloading) return
        viewModelScope.launch {
            checkingUpdate = true
            updateError = ""
            pendingRelease = null
            pendingInstallApk = null
            needsInstallPermission = false
            updateMirrorLabel = ""
            try {
                val client = repo.buildClient(timeoutSec = 9L)
                val result = AppUpdater.checkLatestRelease(getApplication(), client, mirrorSelection)
                updateMirrorLabel = result.usedMirror
                if (result.hasUpdate) {
                    pendingRelease = result.release
                } else {
                    pendingRelease = null
                    showToast("已是最新版本")
                }
                showUpdateDialog = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                updateError = e.message ?: "检查更新失败"
                showUpdateDialog = true
            } finally {
                checkingUpdate = false
            }
        }
    }

    fun downloadUpdate() {
        val release = pendingRelease ?: return
        if (updateDownloading) return
        updateJob?.cancel()
        updateJob = viewModelScope.launch {
            updateDownloading = true
            updateProgress = 0
            updateError = ""
            pendingInstallApk = null
            needsInstallPermission = false
            try {
                val client = repo.buildClient(timeoutSec = 10L)
                val apkFile = AppUpdater.downloadAndVerifyApk(
                    context = getApplication(),
                    client = client,
                    release = release,
                    selection = mirrorSelection,
                    onProgress = { pct, mirror ->
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            if (updateDownloading) {
                                updateProgress = pct
                                updateMirrorLabel = mirror
                            }
                        }
                    },
                )
                updateProgress = 100
                pendingInstallApk = apkFile
                installPendingApk()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                updateError = error.message ?: "下载或校验失败"
            } finally {
                updateDownloading = false
                updateJob = null
            }
        }
    }

    fun installPendingApk() {
        val app = getApplication<Application>()
        val apk = pendingInstallApk?.takeIf { it.exists() } ?: return
        if (!AppUpdater.canInstallPackages(app)) {
            needsInstallPermission = true
            showToast("请先开启「安装未知应用」权限")
            runCatching { AppUpdater.openInstallPermissionSettings(app) }
                .onFailure { updateError = "无法打开系统安装权限设置，请手动开启" }
            return
        }
        needsInstallPermission = false
        runCatching {
            AppUpdater.launchInstaller(app, apk)
            showUpdateDialog = false
        }.onFailure {
            updateError = "拉起系统安装器失败：${it.message ?: it.javaClass.simpleName}"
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
