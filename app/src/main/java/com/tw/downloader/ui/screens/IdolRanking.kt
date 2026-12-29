package com.tw.downloader.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.repository.IDOL_ARTICLES
import com.tw.downloader.data.repository.IdolBoard
import com.tw.downloader.data.repository.parseIdolArticles
import com.tw.downloader.ui.components.*
import com.tw.downloader.ui.theme.TextSecondary
import com.tw.downloader.viewmodel.DiscoverySession
import com.tw.downloader.viewmodel.WaterfallViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ColumnScope.IdolRanking(vm: WaterfallViewModel, play: (List<MediaItem>, Int) -> Unit) {
    val session = vm.discovery
    val board = session.idolBoard
    val context = LocalContext.current
    SectionTabs(IdolBoard.entries.map { it.label }, board.ordinal) {
        if (it != board.ordinal) session.showIdols(IdolBoard.entries[it])
    }
    key(board) {
        var browsing by remember { mutableStateOf(session.idols.isEmpty()) }
        val items = session.idols.map(vm::withHistory).filterNot { it.ignored || it.authorRelation == AuthorRelation.BLOCK }
        BackHandler(enabled = browsing && session.idols.isNotEmpty()) { browsing = false }
        Row(Modifier.fillMaxWidth().padding(start = pageGutter, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (browsing) "等视频卡片出现后读取，可先在原站加载更多。" else "已读取 ${items.size} 条 · 按原站顺序",
                style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.weight(1f))
            if (!browsing) TextButton(onClick = { browsing = true }) { Text("查看原站") }
            else if (session.idols.isNotEmpty()) TextButton(onClick = { browsing = false }) { Text("返回列表") }
            ToolButton(Icons.AutoMirrored.Rounded.OpenInNew, "在浏览器打开") { openExternalUrl(context, board.url) }
        }
        if (browsing) {
            IdolPage(board, session, vm.playbackHistory.incognito) { rows ->
                session.readIdols(board, rows)
                browsing = false
            }
        } else if (items.isEmpty()) {
            EmptyPanel(Icons.Rounded.VisibilityOff, "暂无可显示的视频", "已隐藏不感兴趣的视频和屏蔽的作者。",
                "返回原站", { browsing = true })
        } else {
            var menu by remember { mutableStateOf<MediaItem?>(null) }
            menu?.let { FeedMenu(vm, it, idol = true) { menu = null } }
            LazyVerticalGrid(videoColumns(), contentPadding = gridPadding, horizontalArrangement = gridGap,
                verticalArrangement = gridGap, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                    val video = item.toVideoEntry()
                    val status = when {
                        item.downloaded -> "已下载"
                        item.url in session.unavailable -> "链接失效"
                        else -> vm.downloadProgress(item.id)?.let { "下载 ${it.percent}%" } ?: "#${index + 1}"
                    }
                    VideoCard(video, vm.likes.isLiked(video), { vm.likes.toggle(video) }, { play(items, index) },
                        badge = status, onMore = { menu = item }, progress = vm.playbackHistory.find(video)?.progress ?: 0f)
                }
            }
        }
    }
}

private val idolHosts = setOf("www.twiidol.com", "pbs.twimg.com", "video.twimg.com")

/** Only the site itself loads its content. No JS bridge, simulated clicks or private API client. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ColumnScope.IdolPage(board: IdolBoard, session: DiscoverySession, incognito: Boolean,
                                 onRead: (List<MediaItem>) -> Unit) {
    val scope = rememberCoroutineScope()
    var browser by remember { mutableStateOf<WebView?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(false) }
    fun fail(reason: String) {
        if (failed) return
        failed = true
        message = reason
    }
    LaunchedEffect(board) {
        when {
            WebView.getCurrentWebViewPackage() == null -> fail("系统 WebView 不可用。")
            !session.allowIdolPage() -> fail("TwiIdol 限流或需要验证，已暂停请求。")
            else -> allowed = true
        }
    }
    if (failed) {
        val context = LocalContext.current
        EmptyPanel(Icons.Rounded.CloudOff, "原站未能加载", message, "在浏览器打开",
            { openExternalUrl(context, board.url) })
        return
    }
    if (!allowed) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> browser?.onPause()
                Lifecycle.Event.ON_RESUME -> browser?.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AndroidView(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = !incognito
                if (incognito) settings.cacheMode = WebSettings.LOAD_NO_CACHE
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.mediaPlaybackRequiresUserGesture = true
                settings.setSupportMultipleWindows(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                        !request.isForMainFrame || request.url.toString() != board.url

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val url = request.url
                        if (url.scheme == "https" && (url.port == -1 || url.port == 443) && url.userInfo == null &&
                            url.host in idolHosts) return null
                        return WebResourceResponse("text/plain", "utf-8", null)
                    }

                    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                        ready = false
                        if (url != board.url) {
                            view.stopLoading()
                            fail("页面已跳转，请在浏览器中查看。")
                        }
                    }

                    override fun onPageFinished(view: WebView, url: String) { ready = url == board.url }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        val blocked = request.url.host == "www.twiidol.com" && (response.statusCode == 403 || response.statusCode == 429)
                        if (blocked) session.pauseIdolRequests()
                        if (request.isForMainFrame || blocked) {
                            view.stopLoading()
                            fail("原站返回 HTTP ${response.statusCode}，已停止加载。")
                        }
                    }

                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        browser = null
                        fail("网页进程已退出，请改用浏览器查看。")
                        return true
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) fail("请检查网络连接，或稍后重试。")
                    }
                }
                browser = this
                loadUrl(board.url)
            }
        },
        onRelease = { view ->
            if (browser === view) {
                view.stopLoading()
                view.webViewClient = WebViewClient()
            }
            browser = null
            view.destroy()
        },
    )
    if (!ready || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall,
        color = TextSecondary, modifier = Modifier.padding(horizontal = pageGutter, vertical = 4.dp))
    Button(modifier = Modifier.fillMaxWidth().padding(horizontal = pageGutter, vertical = 6.dp),
        enabled = ready && !busy, onClick = {
            val view = browser ?: return@Button
            if (view.url != board.url) {
                message = "请通过顶部标签选择榜单，再读取当前页。"
                return@Button
            }
            busy = true
            view.evaluateJavascript(IDOL_ARTICLES) { raw ->
                if (browser !== view || failed) return@evaluateJavascript
                scope.launch {
                    val items = withContext(Dispatchers.Default) {
                        runCatching { parseIdolArticles(raw) }.getOrDefault(emptyList())
                    }
                    busy = false
                    if (browser !== view || failed) return@launch
                    if (view.url != board.url) message = "榜单已切换，请使用顶部标签重新选择。"
                    else if (items.isEmpty()) message = "暂未发现可播放的视频。请等待页面加载完成，或切换其他榜单。"
                    else onRead(items)
                }
            }
        }) { Text(if (busy) "正在读取…" else "读取本页视频") }
}
