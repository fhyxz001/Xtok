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
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasPlayback
import com.tw.downloader.ui.components.DouyinBottomBar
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
                            playerIsNas = false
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
                            playerIsNas = false
                            playerLocalSnapshotIds = localList.map { it.id }
                            playerInitialIndex = index
                            navController.navigate(Routes.PLAYER)
                        },
                    )
                }

                composable(
                    Routes.NAS,
                    enterTransition = { fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popEnterTransition = { fadeIn(tween(180)) },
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
