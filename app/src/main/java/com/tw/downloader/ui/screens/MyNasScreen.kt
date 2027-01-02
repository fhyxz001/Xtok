package com.tw.downloader.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tw.downloader.TwApp
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.nas.*
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.MoveRequest
import com.tw.downloader.viewmodel.NasSetup
import com.tw.downloader.viewmodel.NasViewModel
import com.tw.downloader.viewmodel.ServiceStep
import com.tw.downloader.viewmodel.StepNeed
import com.tw.downloader.viewmodel.StepState
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val NasServiceKind.icon: ImageVector get() = when (this) {
    NasServiceKind.DOWNLOAD -> Icons.Rounded.CloudDownload
    NasServiceKind.WEBDAV -> Icons.Rounded.Folder
    NasServiceKind.SMB -> Icons.Rounded.Storage
    NasServiceKind.OPENLIST -> Icons.Rounded.Cloud
}

/** One address and one account for everything the NAS offers. */
@Composable
internal fun MyNasScreen(
    vm: WaterfallViewModel, nas: NasViewModel, onBack: () -> Unit, onLibrary: () -> Unit, onFiles: () -> Unit,
    onTasks: () -> Unit, onEdit: (NasConnection?) -> Unit,
) {
    val app = LocalContext.current.applicationContext as TwApp
    val setup = nas.setup
    val client = vm.nasDownloads
    val known = setup.address
    var editing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(nas.readingConfig) {
        if (!nas.readingConfig && !nas.configError && setup.steps.isEmpty() && setup.move == null && app.pairLink == null) {
            setup.recheck(passive = true)
        }
    }
    LaunchedEffect(nas.readingConfig, setup.pendingRecheck) {
        if (!nas.readingConfig && !nas.configError && setup.pendingRecheck.isNotEmpty() && setup.move == null && app.pairLink == null) {
            setup.recheckPending()
        }
    }
    LaunchedEffect(client.linkId) { vm.sync.checkLink() }
    LaunchedEffect(client.connectionVersion) {
        client.refreshCapabilities()
        client.refresh()
    }
    DisposableEffect(setup) { onDispose { setup.stopSearch() } }

    app.pairLink?.let { link -> PairLinkDialog(link, client, { app.pairLink = null }) { setup.pair(link.code, link); editing = false } }
    setup.move?.let { request -> MoveDialog(request, setup) }

    Column(Modifier.fillMaxSize().background(Background).safeDrawingPadding().imePadding()) {
        SubpageHeader("我的 NAS", onBack)
        LazyColumn(contentPadding = gridPadding, verticalArrangement = gridGap) {
            if (nas.configError) item {
                ActionRow(Icons.Rounded.Lock, "无法读取已保存的连接，原配置已保留", Error, "重试", nas::loadConnections)
            }
            item(key = "address") {
                if (known == null || editing) AddressCard(setup, known?.shortAddress().orEmpty(), cancel = if (known == null) null else ({ editing = false })) { editing = false }
                else NasCard(setup, client, known.shortAddress()) { editing = true }
            }
            if (setup.message.isNotEmpty()) item(key = "message") { Notice(setup.message, Modifier.animateItem()) }
            if (setup.steps.isNotEmpty()) {
                item(key = "services") { ServicesCard(setup, client, onEdit, Modifier.animateItem()) }
                if (setup.steps.any { (kind, step) -> kind != NasServiceKind.DOWNLOAD && step.state == StepState.ACTION && step.need == StepNeed.ACCOUNT }) {
                    item(key = "account") { AccountCard(setup, Modifier.animateItem()) }
                }
            }
            if (client.connected && client.has("status")) item(key = "status") { StatusCard(client, vm::showToast, Modifier.animateItem()) }
            if (client.connected || nas.connections.isNotEmpty()) item(key = "open") {
                SettingsGroup("打开") {
                    if (client.has("library")) ActionRow(Icons.Rounded.VideoLibrary, "NAS 媒体库", detail = "所有已下载的视频", onClick = onLibrary)
                    if (client.connected) ActionRow(AppIcons.Download, "NAS 下载任务",
                        detail = if (client.active) "${client.activeCount} 个进行中" else "", onClick = onTasks)
                    if (nas.connections.isNotEmpty()) ActionRow(Icons.Rounded.Folder, "浏览 NAS 文件",
                        detail = nas.connections.joinToString("、") { it.protocol.label }, onClick = onFiles)
                }
            }
            if (client.connected) item(key = "playback") { PlaybackCard(client) }
            if (client.has("sync")) item(key = "sync") { SyncCard(vm) }
            item(key = "advanced") { AdvancedCard(setup, client, nas.connections, onEdit) }
        }
    }
}

@Composable
private fun Notice(text: String, modifier: Modifier) {
    Row(modifier.fillMaxWidth().background(Surface, posterShape).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Info, null, tint = ActionInk, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, modifier = Modifier.padding(start = 10.dp))
    }
}

// ── Address ──

@Composable
private fun AddressCard(setup: NasSetup, initial: String, cancel: (() -> Unit)?, done: () -> Unit) {
    val focus = LocalFocusManager.current
    var input by rememberSaveable { mutableStateOf(initial) }
    fun connect(text: String) {
        focus.clearFocus()
        if (setup.check(text)) done()
    }
    Column(Modifier.fillMaxWidth().background(Surface, posterShape).animateContentSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("填一次 IP，其他都自动完成", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        Text("App 会在这个地址上查找下载服务、WebDAV、SMB 和 OpenList。查找时不会发送账号或密码。",
            style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        ConnectionField("NAS 的局域网 IP", input, { input = it.take(200) }, "192.168.1.10", KeyboardType.Uri)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { if (setup.scanning) setup.stopSearch() else setup.search() }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                if (setup.scanning) CircularProgressIndicator(progress = { setup.scanProgress }, modifier = Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
                else Icon(AppIcons.Search, null, tint = TextPrimary, modifier = Modifier.size(18.dp))
                Text(if (setup.scanning) "  停止查找" else "  自动查找", color = TextPrimary)
            }
            Button(onClick = { connect(input) }, enabled = input.isNotBlank(), shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("连接") }
        }
        setup.found.forEach { item ->
            Row(Modifier.fillMaxWidth().background(SurfaceVariant, MaterialTheme.shapes.small).padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Dns, null, tint = ActionInk, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.address.shortAddress(), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
                TextButton(onClick = { connect(item.address.toString()) }) { Text("用这台") }
            }
        }
        Text("也可以用系统相机扫描 NAS 网页后台「手机连接」里的二维码。", style = MaterialTheme.typography.bodySmall, color = TextTertiary)
        if (cancel != null) TextButton(onClick = cancel, modifier = Modifier.align(Alignment.End)) { Text("取消", color = TextSecondary) }
    }
}

@Composable
private fun NasCard(setup: NasSetup, client: NasDownloadClient, address: String, edit: () -> Unit) {
    val ready = setup.steps.values.count { it.state == StepState.READY }
    val busy = setup.checking || setup.signingIn || setup.pairing
    Row(Modifier.fillMaxWidth().background(Surface, posterShape).padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Radar(busy, online = ready > 0)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(client.name.ifBlank { "我的 NAS" }, style = MaterialTheme.typography.titleLarge, color = TextPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(address, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when {
                busy -> "正在检查…"
                setup.steps.isEmpty() -> "点右侧按钮检查连接"
                ready == 0 -> "还没有可用的服务"
                else -> "$ready 项服务可用"
            }, style = MaterialTheme.typography.bodySmall, color = if (ready > 0) Success else TextTertiary)
        }
        ToolButton(AppIcons.Refresh, "重新检查", enabled = !busy) { setup.recheck() }
        ToolButton(Icons.Rounded.Edit, "修改地址", action = edit)
    }
}

/** A calm pulse while something is being looked for; a steady dot otherwise. */
@Composable
private fun Radar(active: Boolean, online: Boolean) {
    val pulse = rememberInfiniteTransition(label = "nas pulse")
    val wave by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = AppEaseOut), RepeatMode.Restart), label = "nas wave")
    val tint by animateColorAsState(if (active || online) ActionInk else TextTertiary, label = "nas state")
    val ring = Accent
    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
        if (active) Box(Modifier.matchParentSize().graphicsLayer {
            scaleX = .6f + wave * .55f
            scaleY = .6f + wave * .55f
            alpha = 1f - wave
        }.background(ring.copy(.45f), CircleShape))
        Box(Modifier.size(44.dp).background(SurfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Dns, null, tint = tint, modifier = Modifier.size(24.dp))
        }
    }
}

// ── Services ──

@Composable
private fun ServicesCard(setup: NasSetup, client: NasDownloadClient, onEdit: (NasConnection?) -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().background(Surface, posterShape).animateContentSize().padding(vertical = 6.dp)) {
        NasServiceKind.entries.forEach { kind ->
            val step = setup[kind]
            ServiceRow(kind, step)
            AnimatedVisibility(step.state == StepState.ACTION, enter = expandVertically(tween(260, easing = AppEaseOut)) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(200, easing = AppEaseOut)) + fadeOut(tween(120))) {
                Column(Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, bottom = 10.dp)) {
                    when {
                        kind == NasServiceKind.DOWNLOAD -> PairPanel(setup, legacy = step.need == StepNeed.KEY)
                        step.need == StepNeed.SHARE -> SharePanel(setup)
                        else -> Row {
                            TextButton(onClick = { setup.connect(kind) }) { Text(if (setup.profile.username.isEmpty()) "免登录连接" else "用共用账号连接") }
                            TextButton(onClick = { onEdit(setup.draft(kind)) }) { Text("单独设置", color = TextSecondary) }
                        }
                    }
                }
            }
        }
        if (client.rejected) Text("这台手机的配对已失效，请重新输入配对码。", style = MaterialTheme.typography.bodySmall, color = Error,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
    }
}

@Composable
private fun ServiceRow(kind: NasServiceKind, step: ServiceStep) {
    val fade by animateFloatAsState(if (step.state == StepState.MISSING) .55f else 1f, label = "service")
    Row(Modifier.fillMaxWidth().graphicsLayer { alpha = fade }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(kind.icon, null, tint = TextPrimary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(kind.label, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
            AnimatedContent(step.message.ifEmpty { kind.use }, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) },
                label = "service message") { text ->
                Text(text, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
        AnimatedContent(step.state, transitionSpec = {
            (scaleIn(spring(Spring.DampingRatioMediumBouncy), initialScale = .4f) + fadeIn(tween(160))) togetherWith fadeOut(tween(100))
        }, label = "service state") { state ->
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                when (state) {
                    StepState.CHECKING -> CircularProgressIndicator(Modifier.size(18.dp), color = Accent, strokeWidth = 2.dp)
                    StepState.READY -> Icon(Icons.Rounded.CheckCircle, "已连接", tint = Success)
                    StepState.ACTION -> Icon(Icons.Rounded.ErrorOutline, "需要设置", tint = ActionInk)
                    StepState.MISSING -> Icon(Icons.Rounded.RemoveCircleOutline, "没有找到", tint = TextTertiary)
                    StepState.IDLE -> Unit
                }
            }
        }
    }
}

@Composable
private fun PairPanel(setup: NasSetup, legacy: Boolean) {
    var code by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var manual by rememberSaveable(legacy) { mutableStateOf(legacy) }
    LaunchedEffect(setup.pairError) { if (setup.pairError.isNotEmpty()) { delay(600); code = "" } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (manual) {
            ConnectionField("访问密钥", key, { key = it.take(512); setup.pairError = "" }, "服务端的 XTOK_API_TOKEN", KeyboardType.Password,
                PasswordVisualTransformation(), enabled = !setup.pairing)
            Button(onClick = { setup.connectWithKey(key) }, enabled = key.isNotBlank() && !setup.pairing, shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()) { Text(if (setup.pairing) "正在连接…" else "连接") }
        } else {
            PairCodeField(code, enabled = !setup.pairing, failed = setup.pairError.isNotEmpty()) { text ->
                code = text
                if (text.isNotEmpty()) setup.pairError = ""
                if (text.length == 6) setup.pair(text)
            }
            Text("在 NAS 网页后台打开「手机连接」，输入显示的 6 位数字。", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        AnimatedVisibility(setup.pairError.isNotEmpty()) {
            Text(setup.pairError, style = MaterialTheme.typography.bodySmall, color = Error)
        }
        if (!legacy) TextButton(onClick = { manual = !manual; setup.pairError = "" }, contentPadding = PaddingValues(0.dp)) {
            Text(if (manual) "改用配对码" else "没有配对码？使用访问密钥", color = TextSecondary)
        }
    }
}

@Composable
private fun SharePanel(setup: NasSetup) {
    var share by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (setup.shares.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            setup.shares.forEach { name -> FilterChipPill(name, false) { setup.chooseShare(name) } }
        }
        ConnectionField("共享文件夹", share, { share = it.take(200) }, "例如 video，或 video/电影")
        Button(onClick = { setup.chooseShare(share) }, enabled = share.isNotBlank(), shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth()) { Text("连接") }
    }
}

@Composable
private fun AccountCard(setup: NasSetup, modifier: Modifier) {
    val focus = LocalFocusManager.current
    var username by rememberSaveable { mutableStateOf(setup.profile.username) }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val saved = setup.profile.password.isNotEmpty() && username.trim() == setup.profile.username
    Column(modifier.fillMaxWidth().background(Surface, posterShape).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("NAS 账号", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        Text("WebDAV、SMB 和 OpenList 共用，只填一次。密码在本机加密保存。", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        ConnectionField("用户名", username, { username = it.take(120) }, "登录 NAS 的用户名", enabled = !setup.signingIn)
        ConnectionField("密码", password, { password = it.take(256) }, if (saved) "留空使用已保存的密码" else "密码", KeyboardType.Password,
            if (visible) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                ToolButton(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (visible) "隐藏密码" else "显示密码", TextSecondary) { visible = !visible }
            }, enabled = !setup.signingIn)
        Button(onClick = { focus.clearFocus(); setup.signIn(username, password) }, enabled = !setup.signingIn && username.isNotBlank(),
            shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (setup.signingIn) "正在登录…" else "登录并自动连接")
        }
    }
}

// ── Dialogs ──

@Composable
private fun PairLinkDialog(link: PairLink, client: NasDownloadClient, close: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("连接到这台 NAS？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(link.address.fullAddress(), style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                Text("只有这个二维码来自你自己的 NAS 网页后台时才继续。", color = TextSecondary)
                if (client.connected) Text("会替换现在连接的「${client.name.ifBlank { "NAS" }}」。", color = TextSecondary)
            }
        },
        confirmButton = { TextButton(onClick = { close(); confirm() }) { Text("连接") } },
        dismissButton = { TextButton(onClick = close) { Text("取消", color = TextSecondary) } })
}

@Composable
private fun MoveDialog(request: MoveRequest, setup: NasSetup) {
    AlertDialog(onDismissRequest = setup::cancelMove, title = { Text("NAS 换了地址？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${request.from}  →  ${request.to.fullAddress()}", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                request.origins.distinct().forEach { Text(it, color = TextSecondary) }
                val parts = listOfNotNull(if (request.origins.isNotEmpty()) "${request.origins.size} 个文件连接" else null, if (request.service) "下载服务" else null)
                Text("如果是同一台 NAS，${parts.joinToString("和")}会一起更新，播放历史、离线缓存、索引和书签都会保留。", color = TextSecondary)
                Text("确认是同一台 NAS 后才会向以上地址发送已保存的凭据。", color = TextSecondary)
                if (request.service) Text("选择另一台会断开原下载服务，保留原文件连接。", color = TextSecondary)
            }
        },
        confirmButton = { TextButton(onClick = setup::confirmMove) { Text("同一台，更新地址") } },
        dismissButton = {
            Row {
                TextButton(onClick = setup::useAsNewNas) { Text("是另一台", color = TextSecondary) }
                TextButton(onClick = setup::cancelMove) { Text("取消", color = TextSecondary) }
            }
        })
}

// ── Status, playback, sync ──

@Composable
private fun StatusCard(client: NasDownloadClient, toast: (String) -> Unit, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var status by remember(client.connectionVersion) { mutableStateOf<NasStatus?>(null) }
    var error by remember(client.connectionVersion) { mutableStateOf("") }
    var starting by remember { mutableStateOf(false) }
    suspend fun load() {
        try { status = client.api.status(client.endpoint()); error = "" }
        catch (e: CancellationException) { throw e } catch (e: Exception) { error = nasFailure(e) }
    }
    LaunchedEffect(client.connectionVersion, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                load()
                delay(if (status?.scheduler?.running == true) 3_000L else 30_000L)
            }
        }
    }
    val current = status
    Column(modifier.fillMaxWidth().background(Surface, posterShape).animateContentSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("NAS 状态", style = MaterialTheme.typography.labelLarge, color = TextSecondary)
        if (current == null) {
            Text(error.ifEmpty { "正在读取…" }, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            return@Column
        }
        current.disk?.takeIf { it.total > 0 }?.let { disk ->
            val used by animateFloatAsState(((disk.total - disk.free).toFloat() / disk.total).coerceIn(0f, 1f), tween(700, easing = AppEaseOut), label = "disk")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("存储空间", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                Text("剩余 ${FormatUtils.fmtFileSize(disk.free).ifBlank { "0 B" }}", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            LinearProgressIndicator(progress = { used }, modifier = Modifier.fillMaxWidth().height(4.dp),
                color = if (used > .95f) Error else Success, trackColor = Fill, gapSize = 0.dp, drawStopIndicator = {})
        }
        val facts = listOfNotNull(
            current.library?.let { "视频 ${it.count} 个" + FormatUtils.fmtFileSize(it.size).let { size -> if (size.isBlank()) "" else " · $size" } },
            current.queue?.let { "下载中 ${it.running} · 排队 ${it.pending}" + if (it.failed > 0) " · 失败 ${it.failed}" else "" },
        )
        facts.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = TextPrimary) }
        current.scheduler?.let { task ->
            HorizontalDivider(color = Border)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("定时下载", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    val progress = task.progress
                    val detail = when {
                        task.running && progress != null && progress.total > 0 -> "正在执行 ${progress.done} / ${progress.total}"
                        task.running -> "正在执行"
                        !task.enabled -> "未开启"
                        else -> task.nextRun.clockText().let { if (it.isEmpty()) "已开启" else "下次 $it" }
                    }
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    val last = listOf(task.lastRun.clockText(), task.lastResult.plainText()).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (!task.running && last.isNotEmpty()) Text("上次 $last", style = MaterialTheme.typography.bodySmall, color = TextTertiary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (client.has("run_now")) TextButton(enabled = !starting && !task.running, onClick = {
                    starting = true
                    scope.launch {
                        try {
                            client.api.runNow(client.endpoint())
                            toast("已开始执行定时下载")
                            load()
                        } catch (e: CancellationException) { throw e } catch (e: Exception) { toast(nasFailure(e)) } finally { starting = false }
                    }
                }) { Text(if (task.running) "执行中" else "立即执行") }
            }
        }
        if (error.isNotEmpty()) Text(error, style = MaterialTheme.typography.bodySmall, color = Error)
    }
}

@Composable
private fun PlaybackCard(client: NasDownloadClient) {
    SettingsGroup("下载与播放") {
        SettingSwitch(Icons.Rounded.CloudDownload, "默认下载到 NAS", client.preferred, "下载按钮直接交给 NAS，更多菜单里仍可下载到手机") { client.prefer(it) }
        if (client.has("exists")) SettingSwitch(Icons.Rounded.OfflineBolt, "优先播放 NAS 里的视频", client.preferCopies, "NAS 已有时不再走外网，打不开会自动换回在线") { client.allowCopies(it) }
        if (client.has("relay")) SettingSwitch(Icons.Rounded.SwapHoriz, "没有代理时由 NAS 中转", client.relayAllowed, "在家里的 Wi-Fi 下，列表、封面和视频都由 NAS 代取") { client.allowRelay(it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncCard(vm: WaterfallViewModel) {
    val sync = vm.sync
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("开启跨设备同步？") },
        text = { Text("这台手机上的喜欢、播放进度、稍后再看和作者标记会上传到你自己的 NAS，并与其他已配对的设备合并。本机和 NAS 共享目录里的文件不会同步，无痕模式下自动暂停。") },
        confirmButton = { TextButton(onClick = { confirm = false; sync.enable(true) }) { Text("开启") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消", color = TextSecondary) } })
    SettingsGroup("联动") {
        SettingSwitch(Icons.Rounded.PhoneAndroid, "接收网页「发到手机」", sync.inbox, "收到的视频在「我 → 稍后再看」，不会上传本机记录") { sync.receive(it) }
        SettingSwitch(Icons.Rounded.Sync, "跨设备同步", sync.enabled, when {
            vm.playbackHistory.incognito -> "无痕模式下已暂停"
            sync.error.isNotEmpty() -> sync.error
            sync.busy -> "正在同步…"
            sync.enabled && sync.syncedAt > 0 -> "上次同步 " + FormatUtils.fmtRelativeTime(java.time.Instant.ofEpochSecond(sync.syncedAt).toString()).ifBlank { "刚刚" }
            else -> "默认关闭，数据只存在你的 NAS 上"
        }) { on -> if (on) confirm = true else sync.enable(false) }
        AnimatedVisibility(sync.enabled, enter = expandVertically(tween(240, easing = AppEaseOut)) + fadeIn(), exit = shrinkVertically(tween(180)) + fadeOut()) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SyncKind.entries.forEach { kind -> FilterChipPill(kind.label, kind in sync.kinds) { sync.choose(kind, kind !in sync.kinds) } }
                }
                TextButton(onClick = { scope.launch { sync.syncNow() } }, enabled = !sync.busy && !vm.playbackHistory.incognito) { Text("立即同步") }
            }
        }
    }
}

// ── Advanced ──

@Composable
private fun AdvancedCard(setup: NasSetup, client: NasDownloadClient, connections: List<NasConnection>, onEdit: (NasConnection?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var disconnect by remember { mutableStateOf(false) }
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false }, title = { Text("断开下载服务？") },
        text = { Text("手机会删除保存的密钥，之后需要重新配对。NAS 上的视频、任务和文件连接不受影响。") },
        confirmButton = { TextButton(onClick = { disconnect = false; setup.disconnectService() }) { Text("断开", color = Error) } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("取消", color = TextSecondary) } })
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(220, easing = AppEaseOut), label = "advanced")
    Column(Modifier.fillMaxWidth().background(Surface, posterShape)) {
        TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), contentPadding = PaddingValues(horizontal = 20.dp)) {
            Text("高级", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            Icon(Icons.Rounded.KeyboardArrowDown, if (open) "收起" else "展开", tint = TextSecondary, modifier = Modifier.graphicsLayer { rotationZ = turn })
        }
        AnimatedVisibility(open, enter = expandVertically(tween(240, easing = AppEaseOut)) + fadeIn(), exit = shrinkVertically(tween(180)) + fadeOut()) {
            Column {
                connections.forEach { connection ->
                    val own = connection.id in setup.profile.linked && connection.id !in setup.profile.shared
                    ActionRow(NasServiceKind.of(connection.protocol).icon, connection.name, detail = when {
                        connection.needsPassword -> "需要密码"
                        own -> "${connection.protocol.label} · 单独账号"
                        else -> "${connection.host}:${connection.port}"
                    }) { onEdit(connection) }
                }
                ActionRow(AppIcons.Add, "手动添加连接", ActionInk) { onEdit(null) }
                if (client.connected) ActionRow(Icons.Rounded.CloudOff, "断开下载服务", Error) { disconnect = true }
            }
        }
    }
}
