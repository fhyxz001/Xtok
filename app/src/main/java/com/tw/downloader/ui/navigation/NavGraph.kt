package com.tw.downloader.ui.navigation

import android.Manifest
import android.app.Activity
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Snackbar
import androidx.compose.material3.TextButton
import com.tw.downloader.ui.components.barHeight
import com.tw.downloader.viewmodel.DownloadTab
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.ProxyScheme
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.repository.DiscoverySource
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.sourceKey
import com.tw.downloader.ui.components.AppBottomBar
import com.tw.downloader.ui.components.AppEaseOut
import com.tw.downloader.ui.components.MainTab
import com.tw.downloader.ui.components.DiscoveryCoverScope
import com.tw.downloader.ui.components.LocalDiscoveryCover
import com.tw.downloader.ui.components.PreviewHost
import com.tw.downloader.ui.screens.*
import com.tw.downloader.ui.theme.Background
import com.tw.downloader.viewmodel.LocalFilter
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.PlaybackQueue
import com.tw.downloader.viewmodel.WaterfallViewModel
import com.tw.downloader.viewmodel.sameSourceAs

object Routes {
    const val HOME = "home"
    const val WATERFALL = "waterfall"
    const val DOWNLOADS = "downloads"
    const val DUPLICATES = "duplicates"
    const val PREFERENCES = "preferences"
    const val SEARCH = "search"
    const val LOCAL = "local"
    const val NAS = "nas"
    const val NAS_SHORT = "nas_short"
    const val NAS_EDIT = "nas_edit"
    const val NAS_UPLOAD = "nas_upload"
    const val MY_NAS = "my_nas"
    const val NAS_LIBRARY = "nas_library"
    const val MANAGER = "manager"
    const val PLAYER = "player"
    const val SETTINGS = "settings"
    const val PROXY = "proxy"
    const val PROXY_EDIT = "proxy_edit"
}

private val tabRoutes = setOf(Routes.HOME, Routes.WATERFALL, Routes.LOCAL, Routes.NAS, Routes.DOWNLOADS, Routes.MANAGER)
private val immersiveRoutes = setOf(Routes.PLAYER, Routes.NAS_SHORT)
internal fun usesVideoCanvas(route: String) = route == Routes.HOME || route in immersiveRoutes

private fun fullPageFade(from: String?, to: String?): Boolean =
    from in immersiveRoutes || to in immersiveRoutes || (from in tabRoutes && to in tabRoutes)

private data class NasShortSession(val connectionKey: String, val items: List<NasFeedItem>, val start: Int, val committedAt: Long)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun NavigationContent(vm: WaterfallViewModel, nas: NasViewModel, route: String, content: @Composable SharedTransitionScope.() -> Unit) {
    PreviewHost(vm, nas, route) { SharedTransitionLayout(Modifier.fillMaxSize(), content) }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun TwNavGraph(navController: NavHostController, currentRoute: String) {
    val vm: WaterfallViewModel = viewModel()
    val nasVm: NasViewModel = viewModel()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    LaunchedEffect(vm.playbackHistory.persistent) {
        if (!vm.playbackHistory.persistent) nasVm.clearFolderHistory()
    }
    LaunchedEffect(vm.clearingCache) {
        if (vm.clearingCache) nasVm.invalidateThumbnails()
    }

    var queue by remember { mutableStateOf<PlaybackQueue?>(null) }
    var discoveryCover by remember { mutableStateOf<VideoEntry?>(null) }
    var playerCommittedAt by remember { mutableLongStateOf(0L) }
    var nasShort by remember { mutableStateOf<NasShortSession?>(null) }
    var nasPrivateQuery by remember(nasVm.selectedConnectionId, nasVm.currentPath, vm.playbackHistory.incognito) { mutableStateOf("") }
    var editingScheme by remember { mutableStateOf<ProxyScheme?>(null) }
    var editingConnection by remember { mutableStateOf<NasConnection?>(null) }
    var nasUpload by remember { mutableStateOf(emptyList<LocalMediaItem>()) }

    fun openPlayer(next: PlaybackQueue, cover: VideoEntry? = null) {
        if (navController.currentDestination?.route == Routes.PLAYER) return
        playerCommittedAt = SystemClock.elapsedRealtime()
        discoveryCover = cover?.takeIf { it.poster.isNotBlank() }
        queue = next
        navController.navigate(Routes.PLAYER)
    }

    fun playSaved(video: VideoEntry, videos: List<VideoEntry>) {
        val playlist = videos.sameSourceAs(video)
        val index = playlist.indexOfFirst { it.likeKey == video.likeKey }
        if (index < 0) return
        when {
            video.isNas -> {
                if (nasVm.readingConfig) return vm.showToast("正在读取 NAS 连接，请稍后重试")
                val connection = nasVm.connections.firstOrNull { it.sourceKey() == video.nasSourceKey }
                    ?: return vm.showToast("原 NAS 连接已删除或变更")
                if (connection.needsPassword && !nasVm.media.cached(video)) return vm.showToast("请先在 NAS 中编辑连接并重新输入密码")
                openPlayer(PlaybackQueue.Nas(playlist, connection.id, index), video)
            }
            video.isLocal -> {
                if (vm.localLoading) return vm.showToast("正在读取本地视频，请稍后重试")
                if (vm.localError.isNotEmpty()) return vm.showToast(vm.localError)
                val available = vm.localItems.associate { it.toVideoEntry().likeKey to it.uri }
                val selected = available[video.likeKey] ?: return vm.showToast("本地视频已移除或无权读取")
                val uris = playlist.mapNotNull { available[it.likeKey] }
                openPlayer(PlaybackQueue.Local(uris, uris.indexOf(selected)), video)
            }
            else -> openPlayer(PlaybackQueue.Saved(playlist, index), video)
        }
    }

    fun playMixed(video: VideoEntry, videos: List<VideoEntry>, shuffled: Boolean) {
        val uris = vm.localItems.mapTo(hashSetOf()) { it.uri }
        val playlist = videos.filter { (!it.isLocal || it.src in uris) && nasVm.canPlay(it) }
        val start = playlist.indexOfFirst { it.likeKey == video.likeKey }
        if (start < 0) return vm.showToast("原文件或 NAS 连接不可用，请检查授权")
        openPlayer(PlaybackQueue.Saved(playlist, start, shuffled))
    }
    fun playFile(item: LocalMediaItem) = openPlayer(PlaybackQueue.Local(listOf(item.uri), 0))
    fun back() { navController.popBackStack() }
    var searchAuthor by rememberSaveable { mutableStateOf("") }
    var searchInDiscovery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    fun search() {
        searchAuthor = ""
        searchInDiscovery = navController.currentDestination?.route == Routes.WATERFALL
        navController.navigate(Routes.SEARCH)
    }
    fun authorVideos(handle: String) {
        searchAuthor = handle
        searchInDiscovery = false
        navController.navigate(Routes.SEARCH)
    }

    LaunchedEffect(vm.library.error) {
        if (vm.library.error.isNotBlank()) { vm.showToast(vm.library.error); vm.library.error = "" }
    }
    LaunchedEffect(vm.downloads.error) {
        // Service progress is independent of screen visibility; surface startup failures here.
        if (vm.downloads.error.isNotEmpty()) vm.showToast(vm.downloads.error)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(vm.downloads.pending) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && vm.downloads.pending) {
            val prefs = context.getSharedPreferences("download_options", 0)
            if (!prefs.getBoolean("asked_notifications", false)) {
                prefs.edit().putBoolean("asked_notifications", true).apply()
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    val writePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onWritePermissionResult(it)
    }
    LaunchedEffect(vm.requestWritePermission) {
        if (vm.requestWritePermission) {
            vm.onWritePermissionLaunched()
            writePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    // Android 10+ RecoverableSecurityException delete confirmation (works from both Local and Player)
    val deleteSenderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        vm.onPendingDeleteResolved(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(vm.pendingDeleteSender) {
        val sender = vm.pendingDeleteSender
        if (sender != null) {
            vm.onDeletePermissionLaunched()
            try {
                deleteSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
            } catch (_: android.content.ActivityNotFoundException) {
                vm.onPendingDeleteResolved(false)
            }
        }
    }

    // Surface ViewModel toast messages cleanly
    LaunchedEffect(vm.toastMessage) {
        val msg = vm.toastMessage
        if (msg != null) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            vm.clearToast()
        }
    }

    val nasTasksVisible = currentRoute == Routes.DOWNLOADS && vm.nasDownloadTab
    LaunchedEffect(vm, lifecycle, nasTasksVisible) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.watchNasDownloadCompletions(refresh = !nasTasksVisible) }
    }
    var fullscreen by remember { mutableStateOf(false) }
    fun switchTab(tab: MainTab) {
        if (tab.route == navController.currentDestination?.route) return
        if (currentRoute == Routes.NAS && tab == MainTab.LOCAL && navController.previousBackStackEntry?.destination?.route == Routes.LOCAL) {
            navController.popBackStack()
            return
        }
        if (tab == MainTab.HOME) {
            navController.popBackStack(Routes.HOME, inclusive = false, saveState = true)
            return
        }
        navController.navigate(tab.route) {
            popUpTo(Routes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    fun nas() { if (currentRoute != Routes.NAS) navController.navigate(Routes.NAS) }
    fun editNas(connection: NasConnection?) {
        editingConnection = connection
        nasVm.resetSaveError()
        navController.navigate(Routes.NAS_EDIT)
    }
    // ── My NAS: opened from a pairing link, or by any screen that needs a connection first ──
    val tw = context.applicationContext as com.tw.downloader.TwApp
    fun myNas() { navController.navigate(Routes.MY_NAS) { launchSingleTop = true } }
    LaunchedEffect(tw.pairLink, vm.openNasSetup) {
        if (tw.pairLink != null || vm.openNasSetup) { vm.openNasSetup = false; myNas() }
    }
    LaunchedEffect(vm.openDownloads) {
        if (!vm.openDownloads) return@LaunchedEffect
        vm.openDownloads = false
        // Do not save a transient player or search screen as a tab's return destination.
        while (navController.currentDestination?.route in setOf(Routes.PLAYER, Routes.SEARCH, Routes.DUPLICATES, Routes.NAS_UPLOAD, Routes.NAS_SHORT, Routes.NAS_LIBRARY, Routes.MY_NAS)) {
            if (!navController.popBackStack()) break
        }
        switchTab(MainTab.DOWNLOADS)
    }
    var lastTabRoute by rememberSaveable { mutableStateOf(Routes.HOME) }
    SideEffect { if (currentRoute in tabRoutes) lastTabRoute = currentRoute }
    val showBottomBar = currentRoute in tabRoutes &&
        !(currentRoute == Routes.HOME && fullscreen) &&
        !(currentRoute == Routes.WATERFALL && (vm.selectMode || vm.selectedIds.isNotEmpty())) &&
        !(currentRoute == Routes.LOCAL && (vm.localSelectMode || vm.localSelectedUris.isNotEmpty()))

    val tabEnter = fadeIn(tween(160))
    val tabExit = fadeOut(tween(120))
    val immersiveEnter = fadeIn(tween(240, easing = AppEaseOut))
    val immersiveExit = fadeOut(tween(220, easing = AppEaseOut))

    val pushEnter = slideInHorizontally(
        initialOffsetX = { it / 3 },
        animationSpec = tween(300, easing = AppEaseOut),
    ) + fadeIn(tween(260, easing = AppEaseOut))
    val pushExit = slideOutHorizontally(
        targetOffsetX = { -it / 6 },
        animationSpec = tween(260, easing = AppEaseOut),
    ) + fadeOut(tween(200))
    val popEnter = slideInHorizontally(
        initialOffsetX = { -it / 6 },
        animationSpec = tween(260, easing = AppEaseOut),
    ) + fadeIn(tween(220, easing = AppEaseOut))
    val popExit = slideOutHorizontally(
        targetOffsetX = { it / 3 },
        animationSpec = tween(280, easing = AppEaseOut),
    ) + fadeOut(tween(200))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Background),
    ) {
        NavigationContent(vm, nasVm, currentRoute) {
            val shared = this
            NavHost(
                navController = navController,
                startDestination = Routes.HOME,
                modifier = Modifier.fillMaxSize(),
                // Tabs fade, pushed pages slide, immersive routes fade behind any shared poster.
                // Dialogs/sheets use their own overlay motion and do not alter the tab stack.
                enterTransition = {
                    val from = initialState.destination.route
                    val to = targetState.destination.route
                    if (to in immersiveRoutes) immersiveEnter else if (fullPageFade(from, to)) tabEnter else pushEnter
                },
                exitTransition = {
                    val from = initialState.destination.route
                    val to = targetState.destination.route
                    if (from in immersiveRoutes) immersiveExit else if (fullPageFade(from, to)) tabExit else pushExit
                },
                popEnterTransition = {
                    val from = initialState.destination.route
                    val to = targetState.destination.route
                    if (to in immersiveRoutes) immersiveEnter else if (fullPageFade(from, to)) tabEnter else popEnter
                },
                popExitTransition = {
                    val from = initialState.destination.route
                    val to = targetState.destination.route
                    if (from in immersiveRoutes) immersiveExit else if (fullPageFade(from, to)) tabExit else popExit
                },
            ) {
                composable(Routes.HOME) {
                    HomeScreen(vm, active = currentRoute == Routes.HOME,
                        onRefresh = { vm.home.refresh() }, onSearch = ::search,
                        onDiscover = { switchTab(MainTab.DISCOVER) },
                        fullscreen = fullscreen, setFullscreen = { fullscreen = it })
                }
                composable(Routes.WATERFALL) {
                    val cover = discoveryCover
                    CompositionLocalProvider(LocalDiscoveryCover provides DiscoveryCoverScope(shared, this, cover?.likeKey, cover?.poster, fromGrid = true)) {
                        WaterfallScreen(
                            vm = vm, onSearch = ::search,
                            onIdolPlayer = { items, index ->
                                val videos = items.map { it.toVideoEntry() }
                                openPlayer(PlaybackQueue.Discovery(videos, index), videos.getOrNull(index))
                            },
                            onNavigateToPlayer = { visibleList, index ->
                                openPlayer(PlaybackQueue.Feed(visibleList.map { it.id }, index), visibleList.getOrNull(index)?.toVideoEntry())
                            },
                        )
                    }
                }

                composable(Routes.LOCAL) {
                    val cover = discoveryCover
                    CompositionLocalProvider(LocalDiscoveryCover provides DiscoveryCoverScope(shared, this, cover?.likeKey, cover?.poster, fromGrid = true)) {
                        LocalVideosScreen(
                            vm = vm,
                            onNas = ::nas, onDuplicates = { navController.navigate(Routes.DUPLICATES) },
                            onPushToNas = { items ->
                                nasUpload = items
                                navController.navigate(Routes.NAS_UPLOAD) { launchSingleTop = true }
                            },
                            onNavigateToPlayer = { localList, index ->
                                openPlayer(PlaybackQueue.Local(localList.map { it.uri }, index),
                                    localList.getOrNull(index)?.let { it.toVideoEntry(vm.localThumbOverrides[it.uri].orEmpty()) })
                            },
                        )
                    }
                }

                composable(Routes.NAS) {
                    NasScreen(
                        vm = nasVm,
                        active = currentRoute == Routes.NAS,
                        privateQuery = nasPrivateQuery,
                        onPrivateQuery = { nasPrivateQuery = it },
                        likes = vm.likes,
                        history = vm.playbackHistory,
                        resumePolicy = vm.playerPrefs.resumePolicy,
                        onAddConnection = ::myNas,
                        onEditConnection = ::editNas,
                        onSave = { save -> if (vm.folders.destination.isBlank()) vm.withStorageAccess(save) else save() },
                        onPublished = vm::loadLocalVideos,
                        onShortFeed = { connection, items, index ->
                            if (navController.currentDestination?.route == Routes.NAS) {
                                nasShort = NasShortSession(connection.sourceKey(), items, index, SystemClock.elapsedRealtime())
                                navController.navigate(Routes.NAS_SHORT)
                            }
                        },
                        onPlay = { videos, index, shuffle ->
                            openPlayer(PlaybackQueue.Nas(videos, nasVm.selectedConnectionId, index, shuffle))
                        },
                    )
                }

                composable(Routes.MY_NAS) {
                    MyNasScreen(vm, nasVm, onBack = ::back,
                        onLibrary = { navController.navigate(Routes.NAS_LIBRARY) { launchSingleTop = true } },
                        onFiles = ::nas, onTasks = { vm.showNasDownloads() }, onEdit = ::editNas)
                }
                composable(Routes.NAS_LIBRARY) {
                    NasLibraryScreen(vm, onBack = ::back, onConnect = ::myNas) { videos, index ->
                        openPlayer(PlaybackQueue.Saved(videos, index))
                    }
                }

                composable(Routes.NAS_SHORT) {
                    val session = nasShort
                    val connection = nasVm.connections.firstOrNull { it.sourceKey() == session?.connectionKey && !it.needsPassword }
                    if (session == null || connection == null) {
                        LaunchedEffect(Unit) { if (navController.currentDestination?.route == Routes.NAS_SHORT) back() }
                        return@composable
                    }
                    DisposableEffect(session) { onDispose { if (nasShort === session) nasShort = null } }
                    NasShortFeedScreen(connection, session.items, session.start,
                        privateMode = vm.playbackHistory.incognito,
                        routeActive = currentRoute == Routes.NAS_SHORT,
                        initialCommittedAt = session.committedAt,
                        poster = { entry -> nasVm.videoEntry(entry)?.poster.orEmpty() },
                        offlineUri = { entry -> nasVm.videoEntry(entry)?.let { nasVm.media.offlineUri(it) } },
                        likes = vm.likes,
                        videoEntry = { entry -> nasVm.videoEntry(entry) },
                        prefs = vm.playerPrefs,
                        onToggleMuted = vm::togglePlayerMuted,
                        onMessage = vm::showToast,
                        onClose = { if (navController.currentDestination?.route == Routes.NAS_SHORT) back() })
                }

                composable(Routes.NAS_UPLOAD) {
                    NasUploadScreen(nasVm, nasUpload, onBack = {
                        nasUpload = emptyList()
                        back()
                    }, onAddConnection = { editNas(null) }, onEditConnection = ::editNas, onStarted = {
                        nasUpload = emptyList()
                        vm.clearLocalSelection()
                        navController.navigate(Routes.NAS) {
                            popUpTo(Routes.NAS_UPLOAD) { inclusive = true }
                            launchSingleTop = true
                        }
                    })
                }

                composable(Routes.NAS_EDIT) {
                    fun finishEdit() {
                        editingConnection = null
                        if (navController.currentDestination?.route == Routes.NAS_EDIT) navController.popBackStack()
                    }
                    NasEditScreen(
                        existing = editingConnection, saving = nasVm.saving, saveError = nasVm.saveError,
                        onBack = ::finishEdit,
                        onSave = { saved -> nasVm.updateConnection(saved.id, saved, ::finishEdit) },
                        onDelete = { id -> nasVm.updateConnection(id, null, ::finishEdit) },
                    )
                }

                composable(Routes.MANAGER) {
                    val cover = discoveryCover
                    CompositionLocalProvider(LocalDiscoveryCover provides DiscoveryCoverScope(shared, this, cover?.likeKey, cover?.poster, fromGrid = true)) {
                        ManagerScreen(
                            vm = vm, onAuthor = ::authorVideos,
                            onSettings = { navController.navigate(Routes.SETTINGS) },
                            onPlay = ::playSaved,
                        )
                    }
                }

                composable(Routes.DOWNLOADS) {
                    DownloadScreen(vm, ::playFile, { video -> openPlayer(PlaybackQueue.Saved(listOf(video), 0)) }) {
                        vm.filterFolder(null)
                        vm.filterLocal(LocalFilter.DOWNLOADED)
                        switchTab(MainTab.LOCAL)
                    }
                }
                composable(Routes.DUPLICATES) { DuplicatesScreen(vm, ::back, ::playFile) }
                composable(Routes.PREFERENCES) { ContentPreferences(vm, ::back) }
                composable(Routes.SEARCH) {
                    GlobalSearchScreen(vm, nasVm, ::back, searchAuthor, searchInDiscovery) { video, videos ->
                        playMixed(video, videos, false)
                    }
                }

                composable(Routes.PLAYER) { backStackEntry ->
                    val session = queue
                    if (session == null) {
                        // Process recreation cannot safely restore a network playlist from the route alone.
                        LaunchedEffect(Unit) { navController.popBackStack() }
                        return@composable
                    }
                    val latestSession by rememberUpdatedState(session)
                    // Only clear when this player entry is actually popped, not when navigating forward to NAS setup.
                    DisposableEffect(backStackEntry) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_DESTROY && queue === latestSession) {
                                queue = null
                                discoveryCover = null
                            }
                        }
                        backStackEntry.lifecycle.addObserver(observer)
                        onDispose { backStackEntry.lifecycle.removeObserver(observer) }
                    }
                    val playerVideos = when (session) {
                        is PlaybackQueue.Discovery -> {
                            val activeSource = vm.discovery.source
                            LaunchedEffect(session, vm.discovery.idols, vm.discovery.clips, vm.discovery.sfmItems) {
                                if (queue === session) {
                                    val latest = when (activeSource) {
                                        DiscoverySource.TWI_IDOL -> vm.discovery.idols
                                            .map(vm::withHistory)
                                            .filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
                                            .map { it.toVideoEntry() }
                                        DiscoverySource.TWI_CLIP -> vm.discovery.clips?.items.orEmpty()
                                            .map { vm.withHistory(it.toMediaItem()) }
                                            .filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
                                            .map { it.toVideoEntry() }
                                        DiscoverySource.SFM_COMPILE -> vm.discovery.sfmItems
                                            .map(vm::withHistory)
                                            .filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
                                            .map { it.toVideoEntry() }
                                        DiscoverySource.PEKTINO -> emptyList()
                                    }
                                    if (latest.isNotEmpty()) queue = session.extend(latest)
                                }
                            }
                            remember(session, vm.discovery.idols, vm.discovery.clips, vm.discovery.sfmItems) {
                                session.videos.map(vm.discovery::enrichEntry)
                            }
                        }
                        is PlaybackQueue.Nas -> remember(session, nasVm.connections) { session.videos.map(nasVm::current) }
                        is PlaybackQueue.Local -> {
                            val local = remember(vm.localItems) { vm.localItems.associateBy { it.uri } }
                            session.uris.mapNotNull { uri -> local[uri]?.toVideoEntry(vm.localThumbOverrides[uri].orEmpty()) }
                        }
                        is PlaybackQueue.Saved -> remember(session, vm.onlineItems, vm.localItems, nasVm.connections) {
                            val current = vm.onlineItems.associateBy { it.toVideoEntry().likeKey }
                            val local = vm.localItems.associateBy { it.uri }
                            session.videos.mapNotNull { video ->
                                when {
                                    video.isLocal -> local[video.src]?.toVideoEntry(video.poster)
                                    video.isNas -> nasVm.current(video)
                                    else -> current[video.likeKey]?.toVideoEntry() ?: video
                                }
                            }
                        }
                        is PlaybackQueue.Feed -> {
                            LaunchedEffect(session, vm.visibleItems) {
                                if (queue === session) queue = session.extend(vm.visibleItems)
                            }
                            remember(session, vm.items) { session.resolve(vm.items) }
                        }
                    }
                    val cover = discoveryCover
                    CompositionLocalProvider(LocalDiscoveryCover provides DiscoveryCoverScope(shared, this, cover?.likeKey, cover?.poster)) {
                        PlayerScreen(
                            videos = playerVideos,
                            initialIndex = session.start,
                            vm = vm,
                            nasConnections = nasVm.connections,
                            offlineUri = nasVm.media::offlineUri,
                            shuffled = session.shuffled,
                            routeActive = currentRoute == Routes.PLAYER,
                            initialCommittedAt = playerCommittedAt,
                            openingCover = cover,
                            idolQueue = session is PlaybackQueue.Discovery,
                            // Going back should land on the video being watched, not on the one first opened.
                            onPage = { video ->
                                if (queue === latestSession && discoveryCover?.likeKey != video.likeKey) {
                                    discoveryCover = video.takeIf { it.poster.isNotBlank() }
                                }
                            },
                            onBack = { if (navController.currentDestination?.route == Routes.PLAYER) navController.popBackStack() },
                            onNeedMore = {
                                when (session) {
                                    is PlaybackQueue.Feed -> vm.loadMore()
                                    is PlaybackQueue.Discovery -> when (vm.discovery.source) {
                                        DiscoverySource.TWI_IDOL -> if (!vm.discovery.idolBoard.isRandom) vm.discovery.loadIdols()
                                        DiscoverySource.TWI_CLIP -> vm.discovery.loadClips()
                                        DiscoverySource.SFM_COMPILE -> vm.discovery.loadSfm()
                                        DiscoverySource.PEKTINO -> Unit
                                    }
                                    else -> Unit
                                }
                            },
                        )
                    }
                }

                composable(Routes.SETTINGS) {
                    SettingsScreen(vm, onBack = { navController.popBackStack() }, onProxy = { navController.navigate(Routes.PROXY) },
                        onPreferences = { navController.navigate(Routes.PREFERENCES) }, onNas = ::myNas)
                }

                composable(Routes.PROXY) {
                    ProxyScreen(
                        vm = vm,
                        onBack = { navController.popBackStack() },
                        onEditScheme = { scheme ->
                            editingScheme = scheme
                            navController.navigate(Routes.PROXY_EDIT)
                        },
                    )
                }

                composable(Routes.PROXY_EDIT) {
                    ProxyEditScreen(
                        scheme = editingScheme,
                        onBack = { navController.popBackStack() },
                        onSave = { saved ->
                            val config = vm.proxyConfig
                            val newSchemes = if (editingScheme != null) {
                                config.schemes.map { if (it.id == saved.id) saved else it }
                            } else {
                                config.schemes + saved
                            }
                            val newSelected = if (config.selectedId.isEmpty() && newSchemes.size == 1) {
                                saved.id
                            } else config.selectedId
                            vm.updateProxyConfig(config.copy(schemes = newSchemes, selectedId = newSelected))
                            navController.popBackStack()
                        },
                    )
                }
            }
        }

        fun selectTab(tab: MainTab) {
            if (tab == MainTab.HOME && navController.currentDestination?.route == Routes.HOME) {
                // The familiar second tap on the home tab asks for a new batch.
                if (!vm.home.pager.loading) vm.home.refresh()
                return
            }
            if (tab == MainTab.DOWNLOADS && currentRoute != Routes.DOWNLOADS) {
                val downloads = vm.downloads
                vm.downloadTab = when {
                    downloads.pending -> DownloadTab.TASKS
                    downloads.tasks.any { it.failure.isNotBlank() } -> DownloadTab.FAILED
                    downloads.tasks.isNotEmpty() -> DownloadTab.TASKS
                    vm.completedDownloads.isNotEmpty() -> DownloadTab.COMPLETED
                    else -> DownloadTab.TASKS
                }
            }
            switchTab(tab)
        }
        // Selection actions take the place of primary navigation.
        AnimatedVisibility(
            visible = showBottomBar,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(260, easing = AppEaseOut),
            ) + fadeIn(tween(220)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(200, easing = AppEaseOut),
            ) + fadeOut(tween(180)),
        ) {
            val downloads = vm.downloads
            AppBottomBar(if (currentRoute in tabRoutes) currentRoute else lastTabRoute,
                if (downloads.pending) downloads.percent else null,
                downloads.tasks.count { it.failure.isNotBlank() }, ::selectTab)
        }

        val notice = vm.notice
        var lastNotice by remember { mutableStateOf(notice) }
        SideEffect { if (notice != null) lastNotice = notice }
        LaunchedEffect(notice) {
            if (notice != null) {
                delay(5_000)
                vm.dismissNotice(notice)
            }
        }
        // Over a video the bottom edge belongs to the progress bar. A notice there would swallow every drag for five seconds.
        val overVideo = usesVideoCanvas(currentRoute)
        AnimatedVisibility(
            visible = notice != null,
            modifier = if (overVideo) Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 62.dp)
                else Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                    .padding(start = 12.dp, end = 12.dp, bottom = if (showBottomBar) barHeight + 10.dp else 16.dp),
            enter = fadeIn(tween(180)) + slideInVertically(tween(240, easing = AppEaseOut)) { if (overVideo) -it / 2 else it / 2 },
            exit = fadeOut(tween(160)),
        ) {
            val shown = notice ?: lastNotice ?: return@AnimatedVisibility
            Snackbar(
                action = {
                    TextButton(onClick = { vm.dismissNotice(shown); shown.action() }) {
                        Text(shown.label, color = MaterialTheme.colorScheme.inversePrimary)
                    }
                },
            ) { Text(shown.message) }
        }

    }
}
