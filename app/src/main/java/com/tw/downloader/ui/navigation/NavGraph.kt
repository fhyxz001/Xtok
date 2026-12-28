package com.tw.downloader.ui.navigation

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.ProxyScheme
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasPlayback
import com.tw.downloader.ui.components.DouyinBottomBar
import com.tw.downloader.ui.components.DouyinEaseOut
import com.tw.downloader.ui.components.MainTab
import com.tw.downloader.ui.screens.*
import com.tw.downloader.ui.theme.Background
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.WaterfallViewModel

object Routes {
    const val WATERFALL = "waterfall"
    const val LOCAL = "local"
    const val NAS = "nas"
    const val NAS_EDIT = "nas_edit"
    const val MANAGER = "manager"
    const val PLAYER = "player"
    const val PROXY = "proxy"
    const val PROXY_EDIT = "proxy_edit"
}

@Composable
fun TwNavGraph(navController: NavHostController) {
    val vm: WaterfallViewModel = viewModel()
    val nasVm: NasViewModel = viewModel()
    val context = LocalContext.current

    var playerIsLocal by remember { mutableStateOf(false) }
    var playerIsNas by remember { mutableStateOf(false) }
    var playerInitialIndex by remember { mutableIntStateOf(0) }
    var playerLocalSnapshotIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var playerRemoteSnapshotIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var playerNasVideos by remember { mutableStateOf<List<VideoEntry>>(emptyList()) }
    var playerNasConnId by remember { mutableStateOf("") }
    var editingScheme by remember { mutableStateOf<ProxyScheme?>(null) }
    var editingConnection by remember { mutableStateOf<NasConnection?>(null) }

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
    val showBottomBar = currentRoute in setOf(Routes.WATERFALL, Routes.LOCAL, Routes.NAS, Routes.MANAGER) &&
        !(currentRoute == Routes.WATERFALL && (vm.selectMode || vm.selectedIds.isNotEmpty())) &&
        !(currentRoute == Routes.LOCAL && (vm.localSelectMode || vm.localSelectedIds.isNotEmpty()))

    val tabEnter = fadeIn(tween(260, easing = DouyinEaseOut)) +
        scaleIn(initialScale = 0.97f, animationSpec = tween(260, easing = DouyinEaseOut))
    val tabExit = fadeOut(tween(180, easing = DouyinEaseOut)) +
        scaleOut(targetScale = 0.985f, animationSpec = tween(180, easing = DouyinEaseOut))

    val pushEnter = slideInHorizontally(
        initialOffsetX = { it / 3 },
        animationSpec = tween(300, easing = DouyinEaseOut),
    ) + fadeIn(tween(260, easing = DouyinEaseOut))
    val pushExit = slideOutHorizontally(
        targetOffsetX = { -it / 6 },
        animationSpec = tween(260, easing = DouyinEaseOut),
    ) + fadeOut(tween(200))
    val popEnter = slideInHorizontally(
        initialOffsetX = { -it / 6 },
        animationSpec = tween(260, easing = DouyinEaseOut),
    ) + fadeIn(tween(220, easing = DouyinEaseOut))
    val popExit = slideOutHorizontally(
        targetOffsetX = { it / 3 },
        animationSpec = tween(280, easing = DouyinEaseOut),
    ) + fadeOut(tween(200))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Background),
    ) {
        NavHost(
            navController = navController,
            startDestination = Routes.WATERFALL,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(
                Routes.WATERFALL,
                enterTransition = { tabEnter },
                exitTransition = { tabExit },
                popEnterTransition = { tabEnter },
            ) {
                WaterfallScreen(
                    vm = vm,
                    onNavigateToPlayer = { visibleList, index ->
                        playerIsLocal = false
                        playerIsNas = false
                        playerRemoteSnapshotIds = visibleList.map { it.id }
                        playerInitialIndex = index
                        navController.navigate(Routes.PLAYER)
                    },
                )
            }

            composable(
                Routes.LOCAL,
                enterTransition = { tabEnter },
                exitTransition = { tabExit },
                popEnterTransition = { tabEnter },
            ) {
                LocalVideosScreen(
                    vm = vm,
                    onNavigateToPlayer = { localList, index ->
                        playerIsLocal = true
                        playerIsNas = false
                        playerLocalSnapshotIds = localList.map { it.id }
                        playerInitialIndex = index
                        navController.navigate(Routes.PLAYER)
                    },
                )
            }

            composable(
                Routes.NAS,
                enterTransition = { tabEnter },
                exitTransition = { tabExit },
                popEnterTransition = { tabEnter },
            ) {
                NasScreen(
                    vm = nasVm,
                    onAddConnection = {
                        editingConnection = null
                        navController.navigate(Routes.NAS_EDIT)
                    },
                    onEditConnection = { conn ->
                        editingConnection = conn
                        navController.navigate(Routes.NAS_EDIT)
                    },
                    onPlay = { videos, index, connId ->
                        playerIsLocal = false
                        playerIsNas = true
                        playerNasConnId = connId
                        playerNasVideos = videos
                        playerInitialIndex = index
                        navController.navigate(Routes.PLAYER)
                    },
                )
            }

            composable(
                Routes.NAS_EDIT,
                enterTransition = { pushEnter },
                exitTransition = { pushExit },
                popEnterTransition = { popEnter },
                popExitTransition = { popExit },
            ) {
                NasEditScreen(
                    existing = editingConnection,
                    onBack = { navController.popBackStack() },
                    onSave = { saved ->
                        nasVm.saveConnection(saved)
                        editingConnection = null
                        navController.popBackStack()
                    },
                    onDelete = { id ->
                        nasVm.deleteConnection(id)
                        editingConnection = null
                        navController.popBackStack()
                    },
                )
            }

            composable(
                Routes.MANAGER,
                enterTransition = { tabEnter },
                exitTransition = { tabExit },
                popEnterTransition = { tabEnter },
            ) {
                ManagerScreen(
                    vm = vm,
                    onNavigateToProxy = { navController.navigate(Routes.PROXY) },
                )
            }

            composable(
                Routes.PLAYER,
                enterTransition = {
                    scaleIn(
                        initialScale = 0.91f,
                        animationSpec = tween(300, easing = DouyinEaseOut),
                    ) + slideInVertically(
                        initialOffsetY = { it / 14 },
                        animationSpec = tween(300, easing = DouyinEaseOut),
                    ) + fadeIn(tween(240, easing = DouyinEaseOut))
                },
                exitTransition = {
                    fadeOut(tween(180))
                },
                popEnterTransition = {
                    fadeIn(tween(200))
                },
                popExitTransition = {
                    scaleOut(
                        targetScale = 0.92f,
                        animationSpec = tween(250, easing = DouyinEaseOut),
                    ) + slideOutVertically(
                        targetOffsetY = { it / 14 },
                        animationSpec = tween(250, easing = DouyinEaseOut),
                    ) + fadeOut(tween(200, easing = DouyinEaseOut))
                },
            ) {
                // Build live VideoEntry list so source resolution, download, follow/block update instantly
                val remoteMap = vm.items.associateBy { it.id }
                val localMap = vm.localItems.associateBy { it.id }
                val playerVideos = remember(
                    playerIsLocal,
                    playerIsNas,
                    playerNasVideos,
                    vm.items,
                    vm.localItems,
                    playerRemoteSnapshotIds,
                    playerLocalSnapshotIds,
                ) {
                    when {
                        playerIsNas -> playerNasVideos
                        playerIsLocal -> {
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
                        }

                        else -> {
                            // Start from snapshot order and append newly loaded infinite-scroll items
                            val orderedIds = playerRemoteSnapshotIds +
                                vm.visibleItems.map { it.id }.filter { it !in playerRemoteSnapshotIds }
                            orderedIds.mapNotNull { id -> remoteMap[id]?.toVideoEntry() }
                        }
                    }
                }
                val playbackFactory = remember(playerIsNas, playerNasConnId, nasVm.connections) {
                    if (playerIsNas) {
                        nasVm.connections.firstOrNull { it.id == playerNasConnId }
                            ?.let { conn -> NasPlayback.createDataSourceFactory(context, conn) }
                    } else {
                        null
                    }
                }
                PlayerScreen(
                    videos = playerVideos,
                    initialIndex = playerInitialIndex,
                    vm = vm,
                    playbackFactory = playbackFactory,
                    onBack = { navController.popBackStack() },
                    onNeedMore = {
                        if (!playerIsLocal && !playerIsNas) vm.loadMore(isManualRetry = false)
                    },
                )
            }

            composable(
                Routes.PROXY,
                enterTransition = { pushEnter },
                exitTransition = { pushExit },
                popEnterTransition = { popEnter },
                popExitTransition = { popExit },
            ) {
                ProxyScreen(
                    vm = vm,
                    onBack = { navController.popBackStack() },
                    onEditScheme = { scheme ->
                        editingScheme = scheme
                        navController.navigate(Routes.PROXY_EDIT)
                    },
                )
            }

            composable(
                Routes.PROXY_EDIT,
                enterTransition = { pushEnter },
                exitTransition = { pushExit },
                popEnterTransition = { popEnter },
                popExitTransition = { popExit },
            ) {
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

        // Translucent floating gradient bottom bar
        AnimatedVisibility(
            visible = showBottomBar,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = tween(260, easing = DouyinEaseOut),
            ) + fadeIn(tween(220)),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = tween(200, easing = DouyinEaseOut),
            ) + fadeOut(tween(180)),
        ) {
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
