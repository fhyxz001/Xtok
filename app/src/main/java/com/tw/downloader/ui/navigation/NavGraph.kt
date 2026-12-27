package com.tw.downloader.ui.navigation

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.ProxyScheme
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.components.DouyinBottomBar
import com.tw.downloader.ui.components.MainTab
import com.tw.downloader.ui.screens.*
import com.tw.downloader.ui.theme.Background
import com.tw.downloader.viewmodel.WaterfallViewModel

object Routes {
    const val WATERFALL = "waterfall"
    const val LOCAL = "local"
    const val MANAGER = "manager"
    const val PLAYER = "player"
    const val PROXY = "proxy"
    const val PROXY_EDIT = "proxy_edit"
}

@Composable
fun TwNavGraph(navController: NavHostController) {
    val vm: WaterfallViewModel = viewModel()
    val context = LocalContext.current

    var playerIsLocal by remember { mutableStateOf(false) }
    var playerInitialIndex by remember { mutableIntStateOf(0) }
    var playerLocalSnapshotIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var playerRemoteSnapshotIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var editingScheme by remember { mutableStateOf<ProxyScheme?>(null) }

    // Android 10+ RecoverableSecurityException delete confirmation (works from both Local and Player)
    val deleteSenderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        vm.onPendingDeleteResolved(result.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(vm.pendingDeleteSender) {
        val sender = vm.pendingDeleteSender
        if (sender != null) {
            deleteSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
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

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: Routes.WATERFALL
    val showBottomBar = currentRoute in setOf(Routes.WATERFALL, Routes.LOCAL, Routes.MANAGER) &&
        !(currentRoute == Routes.WATERFALL && (vm.selectMode || vm.selectedIds.isNotEmpty())) &&
        !(currentRoute == Routes.LOCAL && (vm.localSelectMode || vm.localSelectedIds.isNotEmpty()))

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Background),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            NavHost(navController = navController, startDestination = Routes.WATERFALL) {
                composable(
                    Routes.WATERFALL,
                    enterTransition = { fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                ) {
                    WaterfallScreen(
                        vm = vm,
                        onNavigateToPlayer = { visibleList, index ->
                            playerIsLocal = false
                            playerRemoteSnapshotIds = visibleList.map { it.id }
                            playerInitialIndex = index
                            navController.navigate(Routes.PLAYER)
                        },
                    )
                }

                composable(
                    Routes.LOCAL,
                    enterTransition = { fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                ) {
                    LocalVideosScreen(
                        vm = vm,
                        onNavigateToPlayer = { localList, index ->
                            playerIsLocal = true
                            playerLocalSnapshotIds = localList.map { it.id }
                            playerInitialIndex = index
                            navController.navigate(Routes.PLAYER)
                        },
                    )
                }

                composable(
                    Routes.MANAGER,
                    enterTransition = { fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                ) {
                    ManagerScreen(
                        vm = vm,
                        onNavigateToProxy = { navController.navigate(Routes.PROXY) },
                    )
                }

                composable(
                    Routes.PLAYER,
                    enterTransition = { fadeIn(tween(220)) },
                    exitTransition = { fadeOut(tween(180)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { fadeOut(tween(180)) },
                ) {
                    // Build live VideoEntry list so source resolution, download, follow/block update instantly
                    val remoteMap = vm.items.associateBy { it.id }
                    val localMap = vm.localItems.associateBy { it.id }
                    val playerVideos = remember(playerIsLocal, vm.items, vm.localItems, playerRemoteSnapshotIds, playerLocalSnapshotIds) {
                        if (playerIsLocal) {
                            playerLocalSnapshotIds.mapNotNull { id ->
                                localMap[id]?.let { local ->
                                    VideoEntry(
                                        id = local.id,
                                        src = local.uri,
                                        poster = local.coverPath ?: vm.localThumbOverrides[local.id].orEmpty(),
                                        title = local.title,
                                        durationSec = local.durationSec,
                                        postedAt = local.postedAt,
                                        tweetUrl = local.tweetUrl,
                                        tweetAccount = local.tweetAccount,
                                        authorUrl = local.authorUrl,
                                        urlCd = local.urlCd,
                                        isLocal = true,
                                    )
                                }
                            }
                        } else {
                            // Start from snapshot order and append newly loaded infinite-scroll items
                            val orderedIds = playerRemoteSnapshotIds +
                                vm.visibleItems.map { it.id }.filter { it !in playerRemoteSnapshotIds }
                            orderedIds.mapNotNull { id -> remoteMap[id]?.toVideoEntry() }
                        }
                    }
                    val deletedBeforeIds = remember(vm.items) {
                        vm.items.filter { it.deletedBefore }.mapTo(mutableSetOf()) { it.id }
                    }
                    val playerOkHttp = remember(vm.proxyConfig) {
                        vm.repo.buildClient(vm.proxyConfig)
                    }

                    PlayerScreen(
                        videos = playerVideos,
                        initialIndex = playerInitialIndex,
                        okHttpClient = playerOkHttp,
                        playerPrefs = vm.playerPrefs,
                        onToggleMute = { vm.togglePlayerMuted() },
                        onToggleLoop = { vm.togglePlayerLoop() },
                        onCycleRate = { vm.cyclePlayerRate() },
                        onBack = { navController.popBackStack() },
                        onDownload = { entry -> vm.downloadSingle(entry) },
                        downloadingIds = vm.downloadingIds,
                        downloadProgressMap = vm.downloadProgressMap,
                        downloadedIds = vm.downloadedIds,
                        deletedBeforeIds = deletedBeforeIds,
                        authorRelationProvider = { handle ->
                            val norm = vm.repo.historyDb.normalizeHandle(handle)
                            when {
                                vm.follows.any { it.handle == norm } -> AuthorRelation.FOLLOW
                                vm.blocks.any { it.handle == norm } -> AuthorRelation.BLOCK
                                else -> AuthorRelation.NONE
                            }
                        },
                        onSetAuthorRelation = { handle, rel -> vm.setAuthorRelation(handle, rel) },
                        onIgnore = { entry ->
                            vm.items.find { it.id == entry.id }?.let { vm.toggleIgnore(it) }
                        },
                        onResolveSource = { entry ->
                            vm.items.find { it.id == entry.id }?.let { vm.resolveSource(it) }
                        },
                        resolvingSourceIds = vm.resolvingSourceIds,
                        onCaptureCover = { entry, posMs ->
                            vm.captureLocalCover(entry.id, entry.src, posMs)
                        },
                        onDeleteLocal = { entry ->
                            vm.localItems.find { it.id == entry.id }?.let {
                                vm.deleteLocalItems(listOf(it))
                            }
                        },
                        onNeedMore = {
                            if (!playerIsLocal) vm.loadMore(isManualRetry = false)
                        },
                        posterOverrideProvider = { id ->
                            if (playerIsLocal) null else vm.thumbnailOverrides[id]
                        },
                    )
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

        if (showBottomBar) {
            DouyinBottomBar(
                currentRoute = currentRoute,
                onSelect = { tab: MainTab ->
                    if (currentRoute != tab.route) {
                        navController.navigate(tab.route) {
                            popUpTo(Routes.WATERFALL) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
            )
        }
    }
}

private fun MediaItem.toVideoEntry(): VideoEntry = VideoEntry(
    id = id,
    src = url,
    poster = thumbnail,
    title = title,
    pv = pv,
    favorite = favorite,
    commentCount = commentCount,
    durationSec = duration,
    postedAt = postedAt,
    tweetUrl = tweetUrl,
    tweetAccount = tweetAccount,
    authorUrl = authorUrl,
    urlCd = urlCd,
    isLocal = false,
)
