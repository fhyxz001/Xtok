package com.tw.downloader.data.repository

import android.content.Context
import com.tw.downloader.data.local.HistoryDbHelper
import com.tw.downloader.data.model.*
import com.tw.downloader.data.network.readResponse
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.math.roundToLong

/**
 * pektino.com API & SSR client mirroring reference project app/media_api.py.
 */
class MediaRepository(context: Context) {

    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    val historyDb = HistoryDbHelper(appContext).also { it.migrateLegacyRecordsIfNeeded() }

    private val sharedConnectionPool = ConnectionPool(12, 5, TimeUnit.MINUTES)
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 32
        maxRequestsPerHost = 16
    }

    @Volatile
    private var httpClient: OkHttpClient = buildClient(getProxyConfig())
    internal val twiClip = TwiClipClient(client = { httpClient })
    internal val twiIdol = TwiIdolClient(client = { httpClient })
    internal val sfmCompile = SfmCompileClient(client = { httpClient })

    fun buildClient(proxyConfig: ProxyConfig = getProxyConfig(), timeoutSec: Long = 30L): OkHttpClient =
        buildClient(proxyConfig, timeoutSec, isolateTransport = false)

    // Reuse connections within a workload, without sharing the playback pool with downloads.
    private var playbackClient: OkHttpClient? = null
    private var downloadClient: OkHttpClient? = null

    @Synchronized
    fun getPlaybackClient(): OkHttpClient = playbackClient
        ?: buildClient(getProxyConfig(), timeoutSec = 15L, isolateTransport = true).also { playbackClient = it }

    @Synchronized
    fun getDownloadClient(): OkHttpClient = downloadClient
        ?: buildClient(getProxyConfig(), timeoutSec = 25L, isolateTransport = true).also { downloadClient = it }

    private fun buildClient(
        proxyConfig: ProxyConfig,
        timeoutSec: Long,
        isolateTransport: Boolean,
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
        if (isolateTransport) {
            builder.connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        } else {
            builder.connectionPool(sharedConnectionPool).dispatcher(sharedDispatcher)
        }
        applyProxy(builder, proxyConfig)
        return builder.build()
    }

    private fun applyProxy(builder: OkHttpClient.Builder, proxyConfig: ProxyConfig) {
        if (proxyConfig.enabled && proxyConfig.selectedId.isNotEmpty()) {
            val scheme = proxyConfig.schemes.find { it.id == proxyConfig.selectedId }
            if (scheme != null) {
                builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(scheme.host, scheme.port)))
            }
        }
    }

    fun buildClientForScheme(scheme: ProxyScheme?, timeoutSec: Long = PROBE_TIMEOUT_SEC): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
        if (scheme != null) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(scheme.host, scheme.port)))
        }
        return builder.build()
    }

    @Synchronized
    fun refreshApi() {
        httpClient = buildClient(getProxyConfig())
        playbackClient = null
        downloadClient = null
    }

    /**
     * Fetch remote media list from pektino.com.
     * - Ranking tabs (daily/weekly/monthly/all) or any category filter use `/api/media` JSON API
     *   (with SSR HTML fallback on page 1 without category if the API fails).
     * - Discovery tabs (treasure/trending/random) without category use Next.js SSR HTML parsing.
     */
    suspend fun fetchMedia(
        range: FeedRange = FeedRange.DAILY,
        page: Int = 1,
        perPage: Int = getPerPage(),
        category: String = "",
        sort: String = "",
    ): WaterfallPage = withContext(Dispatchers.IO) {
        val safePage = page.coerceAtLeast(1)
        val safePerPage = if (perPage in ALLOWED_PER_PAGE) perPage else 30
        if (range == FeedRange.FOR_YOU) {
            val sources = listOf(FeedRange.DAILY, FeedRange.WEEKLY, FeedRange.RANDOM)
            val pages = sources.map { source -> async {
                try { fetchMedia(source, safePage, safePerPage) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            } }.awaitAll().filterNotNull()
            if (pages.isEmpty()) throw IOException("推荐内容加载失败")
            return@withContext WaterfallPage(pages.flatMap { it.items }.distinctBy { it.id }, safePage, safePerPage, pages.any { it.hasNext })
        }
        val safeCat = if (WATERFALL_CATEGORIES.any { it.slug == category }) category else ""
        val safeSort = if (sort == "pv" || sort == "favorite") sort else ""

        if (range.isDiscover && safeCat.isEmpty()) {
            fetchSsrMedia(range, safePage, safePerPage, safeSort)
        } else {
            try {
                fetchApiMedia(range, safePage, safePerPage, safeCat, safeSort)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (apiError: Exception) {
                // Resilient fallback to SSR HTML for ranking tabs on page 1 with no category filter
                if (!range.isDiscover && safePage == 1 && safeCat.isEmpty()) {
                    try {
                        fetchSsrMedia(range, 1, safePerPage, safeSort)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        throw apiError
                    }
                } else {
                    throw apiError
                }
            }
        }
    }

    private suspend fun fetchApiMedia(
        range: FeedRange,
        page: Int,
        perPage: Int,
        category: String,
        sort: String,
    ): WaterfallPage {
        val rangeParam = if (range.isDiscover) "all" else range.apiParam
        val url = MEDIA_API_URL.toHttpUrl().newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("per_page", perPage.toString())
            .addQueryParameter("range", rangeParam)
            .addQueryParameter("ids", "")
            .addQueryParameter("category", category)
            .addQueryParameter("isFilteredOnly", "0")
            .addQueryParameter("sort", sort.ifEmpty { "pv" })
            .build()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "application/json")
            .get()
            .build()

        val (statusCode, rawBody) = executeRequest(request)
        if (statusCode !in 200..299) {
            throw IllegalStateException("HTTP $statusCode")
        }
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) {
            throw IllegalStateException("API 返回空响应（HTTP $statusCode），请检查接口或代理设置")
        }
        val payload = try {
            json.parseToJsonElement(trimmed).jsonObject
        } catch (e: Exception) {
            val preview = trimmed.take(120)
            throw IllegalStateException("API 返回非 JSON 内容：$preview")
        }
        val rawItems = payload["items"]?.let { it as? JsonArray }
            ?: throw IllegalStateException("API 返回的 items 不是数组")

        val items = rawItems.mapNotNull { normalizeMediaItem(it) }.distinctBy { it.id }
        val currentPage = payload["currentPage"]?.jsonPrimitive?.intOrNull
        val lastPage = payload["lastPage"]?.jsonPrimitive?.intOrNull
        val hasNext = if (currentPage != null && lastPage != null) {
            currentPage < lastPage
        } else {
            rawItems.size >= perPage
        }
        return WaterfallPage(items = items, page = page, perPage = perPage, hasNext = hasNext)
    }

    private suspend fun fetchSsrMedia(
        range: FeedRange,
        page: Int,
        perPage: Int,
        sort: String,
    ): WaterfallPage {
        val path = when (range) {
            FeedRange.FOR_YOU -> error("推荐频道由多个来源合并")
            FeedRange.DAILY -> "$SITE_ORIGIN/zh-CN"
            FeedRange.WEEKLY -> "$SITE_ORIGIN/zh-CN/weekly"
            FeedRange.MONTHLY -> "$SITE_ORIGIN/zh-CN/monthly"
            FeedRange.ALL -> "$SITE_ORIGIN/zh-CN/all"
            FeedRange.TREASURE -> "$SITE_ORIGIN/zh-CN/treasure"
            FeedRange.TRENDING -> "$SITE_ORIGIN/zh-CN/trending"
            FeedRange.RANDOM -> "$SITE_ORIGIN/zh-CN/random"
        }

        val urlBuilder = path.toHttpUrl().newBuilder()
        if (range != FeedRange.RANDOM) {
            val effectiveSort = when {
                sort.isNotEmpty() -> sort
                range == FeedRange.TREASURE -> "favorite"
                else -> ""
            }
            if (effectiveSort.isNotEmpty()) urlBuilder.addQueryParameter("sort", effectiveSort)
            if (page > 1) urlBuilder.addQueryParameter("page", page.toString())
        }

        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
        if (range == FeedRange.RANDOM) {
            reqBuilder.header("Cache-Control", "no-cache")
        }

        val (statusCode, html) = executeRequest(reqBuilder.build())
        if (statusCode !in 200..299) {
            throw IllegalStateException("HTTP $statusCode")
        }
        if (html.isBlank()) {
            throw IllegalStateException("页面返回空响应（HTTP $statusCode），请检查网络或代理设置")
        }

        val items = parseSsrMediaItems(html)
        val hasNext = if (range == FeedRange.RANDOM) {
            items.isNotEmpty()
        } else {
            val maxPage = PAGE_PARAM_REGEX.findAll(html)
                .mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }
                .maxOrNull()
            if (maxPage != null) page < maxPage else items.size >= 20
        }
        return WaterfallPage(items = items, page = page, perPage = perPage, hasNext = hasNext)
    }

    /**
     * Fetch `/zh-CN/movie/{url_cd}` to enrich tweet_url, tweet_account and author_url.
     */
    suspend fun fetchMovieSourceInfo(urlCd: String): SourceLinks = withContext(Dispatchers.IO) {
        val slug = urlCd.trim()
        if (!URL_CD_REGEX.matches(slug)) {
            throw IllegalArgumentException("无效的视频标识 url_cd")
        }
        val request = Request.Builder()
            .url("$SITE_ORIGIN/zh-CN/movie/$slug")
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()

        val client = buildClient(getProxyConfig(), timeoutSec = PROBE_TIMEOUT_SEC)
        val (statusCode, html) = executeRequest(request, client)
        if (statusCode !in 200..299) {
            throw IllegalStateException("HTTP $statusCode")
        }
        parseMovieSourceLinks(html)
    }

    /**
     * Lightweight connectivity probe against `/api/media`, matching reference project `probe_source`.
     * If [scheme] is null, tests direct connection; otherwise tests through the given HTTP proxy scheme.
     */
    suspend fun probeSource(scheme: ProxyScheme?): ProbeResult = withContext(Dispatchers.IO) {
        val url = MEDIA_API_URL.toHttpUrl().newBuilder()
            .addQueryParameter("page", "1")
            .addQueryParameter("per_page", "1")
            .addQueryParameter("range", "all")
            .addQueryParameter("ids", "")
            .addQueryParameter("category", "")
            .addQueryParameter("isFilteredOnly", "0")
            .addQueryParameter("sort", "pv")
            .build()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "application/json")
            .get()
            .build()

        val client = buildClientForScheme(scheme, timeoutSec = PROBE_TIMEOUT_SEC)
        val started = System.nanoTime()
        try {
            client.newCall(request).readResponse { resp ->
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                val body = resp.body?.string().orEmpty()
                if (resp.code != 200) {
                    return@readResponse ProbeResult(
                        ok = false,
                        statusCode = resp.code,
                        elapsedMs = elapsedMs,
                        error = "HTTP ${resp.code}",
                    )
                }
                val count = try {
                    val arr = json.parseToJsonElement(body).jsonObject["items"] as? JsonArray
                    checkNotNull(arr).size
                } catch (_: Exception) {
                    return@readResponse ProbeResult(
                        ok = false,
                        statusCode = resp.code,
                        elapsedMs = elapsedMs,
                        error = "响应不是合法 JSON",
                    )
                }
                ProbeResult(ok = true, statusCode = resp.code, elapsedMs = elapsedMs, itemCount = count)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exc: Exception) {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            ProbeResult(
                ok = false,
                elapsedMs = elapsedMs,
                error = friendlyError(exc, usingProxy = scheme != null),
            )
        }
    }

    private suspend fun executeRequest(
        request: Request,
        client: OkHttpClient = httpClient,
    ): Pair<Int, String> {
        val usingProxy = getProxyConfig().let { it.enabled && it.selectedId.isNotEmpty() }
        return try {
            client.newCall(request).readResponse { response ->
                response.code to (response.body?.string().orEmpty())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exc: Exception) {
            throw IllegalStateException(friendlyError(exc, usingProxy), exc)
        }
    }

    private fun friendlyError(exc: Exception, usingProxy: Boolean): String {
        val msg = (exc.message ?: exc.javaClass.simpleName).take(220)
        return when {
            usingProxy && exc is ConnectException ->
                "$msg（HTTP 代理连接失败：请确认代理地址与端口正确且代理服务已启动）"
            exc is SSLException || exc is SocketTimeoutException || exc is IOException ->
                "$msg（无法连通 pektino.com 或连接超时：若当前网络无法直连，请在代理设置中启用可用的 HTTP 代理）"
            else -> msg
        }
    }

    // ── Parsing helpers (exact parity with app/media_api.py) ──

    private fun parseSsrMediaItems(html: String): List<MediaItem> {
        val rscText = extractFlightPayload(html) ?: html
        val candidates = mutableListOf<List<MediaItem>>()

        for (match in INITIAL_ITEMS_KEY_REGEX.findAll(rscText)) {
            val arrStart = rscText.indexOf('[', match.range.first)
            if (arrStart < 0) continue
            val rawArr = extractBalancedArray(rscText, arrStart) ?: continue
            val jsonArr = try {
                json.parseToJsonElement(rawArr) as? JsonArray
            } catch (_: Exception) {
                null
            } ?: continue
            val firstObj = jsonArr.firstOrNull() as? JsonObject ?: continue
            val looksLikeMedia = (firstObj.containsKey("url") || firstObj.containsKey("mp4")) &&
                (firstObj.containsKey("id") || firstObj.containsKey("url_cd"))
            if (!looksLikeMedia) continue

            val parsed = jsonArr.mapNotNull { normalizeMediaItem(it) }
            if (parsed.isNotEmpty()) {
                candidates.add(parsed)
            }
        }

        val best = candidates.maxByOrNull { it.size } ?: return emptyList()
        return best.distinctBy { it.id }
    }

    private fun parseMovieSourceLinks(html: String): SourceLinks {
        val rscText = extractFlightPayload(html).orEmpty()
        val blob = "$rscText\n$html"

        var tweetUrl = Regex("\"tweet_url\"\\s*:\\s*\"([^\"]+)\"")
            .find(blob)?.groupValues?.getOrNull(1)
            ?.let { unescapeBasicJson(it) }
            ?.let { FormatUtils.safeHttpUrl(it) }
            .orEmpty()
        var tweetAccount = Regex("\"tweet_account\"\\s*:\\s*\"([^\"]+)\"")
            .find(blob)?.groupValues?.getOrNull(1)
            ?.let { cleanHandle(it) }
            .orEmpty()

        if (tweetUrl.isEmpty()) {
            val postMatch = X_POST_URL_REGEX.find(blob)
            if (postMatch != null) {
                tweetUrl = postMatch.value
                if (tweetAccount.isEmpty()) {
                    tweetAccount = cleanHandle(postMatch.groupValues.getOrNull(1))
                }
            }
        }
        return extractSourceLinks(tweetUrl, tweetAccount)
    }

    private fun unescapeBasicJson(s: String): String =
        s.replace("\\/", "/").replace("\\u0026", "&")

    private fun normalizeMediaItem(element: JsonElement): MediaItem? {
        val obj = element as? JsonObject ?: return null

        val rawUrl = listOf("mp4", "url", "video_url", "src", "source")
            .firstNotNullOfOrNull { key ->
                obj.strOrNull(key)?.takeIf { FormatUtils.safeHttpUrl(it) != null }
            } ?: return null

        val urlCd = obj.strOrNull("url_cd").orEmpty()
        val rawId = obj.strOrNull("id").orEmpty().takeIf { it != "0" }.orEmpty()
        val id = rawId.ifEmpty { urlCd.ifEmpty { generateVideoId(rawUrl) } }
        if (id.isEmpty()) return null

        val thumb = obj.strOrNull("thumbnail")?.let { FormatUtils.safeHttpUrl(it) }.orEmpty()
        val links = extractSourceLinks(
            obj.strOrNull("tweet_url"),
            obj.strOrNull("tweet_account") ?: obj.strOrNull("author"),
        )

        val title = obj.strOrNull("title")
            ?: obj.strOrNull("anime_title")
            ?: links.tweetAccount.takeIf { it.isNotEmpty() }?.let { "@$it" }
            ?: urlCd.ifEmpty { id }

        val duration = normalizeDuration(obj.longOrNull("time") ?: obj.longOrNull("duration"))
        val pv = obj.longOrNull("pv")
        val favorite = obj.longOrNull("favorite")
        val commentCount = obj.longOrNull("commentCount")
            ?: (obj["_count"] as? JsonObject)?.longOrNull("comments")
        val postedAt = obj.strOrNull("posted_at").orEmpty()

        return MediaItem(
            id = id,
            url = rawUrl,
            thumbnail = thumb,
            title = title,
            duration = duration,
            favorite = favorite,
            pv = pv,
            commentCount = commentCount,
            postedAt = postedAt,
            tweetUrl = links.tweetUrl,
            tweetAccount = links.tweetAccount,
            authorUrl = links.authorUrl,
            urlCd = urlCd,
            provider = "pektino",
        )
    }

    private fun extractSourceLinks(tweetUrlRaw: String?, tweetAccountRaw: String?): SourceLinks {
        val tweetUrl = FormatUtils.safeHttpUrl(tweetUrlRaw).orEmpty()
        var handle = cleanHandle(tweetAccountRaw)

        if (handle.isEmpty() && tweetUrl.isNotEmpty()) {
            try {
                val uri = URI(tweetUrl)
                val host = uri.host?.lowercase().orEmpty()
                if (host in X_HOSTS) {
                    val m = X_PROFILE_PATH_REGEX.find(uri.path.orEmpty())
                    if (m != null) handle = cleanHandle(m.groupValues.getOrNull(1))
                }
            } catch (_: Exception) {
            }
        }
        val authorUrl = if (handle.isNotEmpty()) "https://x.com/$handle" else ""
        return SourceLinks(tweetUrl = tweetUrl, tweetAccount = handle, authorUrl = authorUrl)
    }

    private fun cleanHandle(raw: String?): String {
        val text = raw?.trim()?.trimStart('@').orEmpty()
        return if (text.isNotEmpty() &&
            text.lowercase() !in RESERVED_X_PATHS &&
            HANDLE_REGEX.matches(text)
        ) {
            text
        } else {
            ""
        }
    }

    private fun normalizeDuration(raw: Long?): Long? {
        if (raw == null || raw <= 0L) return null
        return if (raw > 10_000L) maxOf(1L, (raw / 1000.0).roundToLong()) else raw
    }

    private fun generateVideoId(url: String): String {
        try {
            val path = URI(url).path.orEmpty().trim('/')
            for (part in path.split('/')) {
                if (part.length >= 15 && part.all { it.isDigit() }) return part
            }
            val file = path.substringAfterLast('/')
            val stem = file.substringBeforeLast('.')
            if (stem.isNotEmpty()) return stem
        } catch (_: Exception) {
        }
        val digest = MessageDigest.getInstance("MD5").digest(url.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun extractFlightPayload(html: String): String? {
        val marker = "self.__next_f.push("
        val chunks = StringBuilder()
        var searchFrom = 0
        var found = false

        while (true) {
            val markerIdx = html.indexOf(marker, searchFrom)
            if (markerIdx == -1) break
            var idx = markerIdx + marker.length
            while (idx < html.length && html[idx].isWhitespace()) idx++
            if (idx >= html.length || html[idx] != '[') {
                searchFrom = markerIdx + marker.length
                continue
            }
            val arrayJson = extractBalancedArray(html, idx)
            if (arrayJson != null) {
                try {
                    val chunk = json.parseToJsonElement(arrayJson).jsonArray
                    chunk.getOrNull(1)?.jsonPrimitive?.contentOrNull?.let {
                        chunks.append(it)
                        chunks.append('\n')
                        found = true
                    }
                } catch (_: Exception) {
                }
                searchFrom = idx + arrayJson.length
            } else {
                searchFrom = markerIdx + marker.length
            }
        }
        return if (found) chunks.toString() else null
    }

    private fun extractBalancedArray(text: String, start: Int, maxScan: Int = 400_000): String? {
        var depth = 0
        var idx = start
        val limit = minOf(text.length, start + maxScan)
        while (idx < limit) {
            when (text[idx]) {
                '"' -> {
                    idx++
                    while (idx < limit) {
                        val c = text[idx]
                        if (c == '\\') {
                            idx += 2
                            continue
                        }
                        if (c == '"') break
                        idx++
                    }
                }
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return text.substring(start, idx + 1)
                }
            }
            idx++
        }
        return null
    }

    private fun JsonObject.strOrNull(key: String): String? {
        val el = this[key] as? JsonPrimitive ?: return null
        if (el is JsonNull) return null
        return el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.longOrNull(key: String): Long? {
        val el = this[key] as? JsonPrimitive ?: return null
        if (el is JsonNull) return null
        return el.longOrNull ?: el.contentOrNull?.trim()?.toLongOrNull()
    }

    // ── Preferences (Proxy, Feed, Player) ──

    fun getProxyConfig(): ProxyConfig {
        val raw = prefs.getString("proxy_config", null) ?: return ProxyConfig()
        return try {
            json.decodeFromString<ProxyConfig>(raw)
        } catch (_: Exception) {
            ProxyConfig()
        }
    }

    fun saveProxyConfig(config: ProxyConfig) {
        prefs.edit().putString("proxy_config", json.encodeToString(config)).apply()
    }

    fun getPerPage(): Int =
        prefs.getInt("waterfall_per_page", 30).let { if (it in ALLOWED_PER_PAGE) it else 30 }

    fun savePerPage(perPage: Int) {
        val safe = if (perPage in ALLOWED_PER_PAGE) perPage else 30
        prefs.edit().putInt("waterfall_per_page", safe).apply()
    }

    internal fun discoverySelection() = DiscoverySelection(
        source = savedEnum("discovery_source", DiscoverySource.PEKTINO),
        idol = savedEnum("discovery_idol", IdolBoard.WEEK),
        clips = savedEnum("discovery_clips", ClipBoard.DAY),
        sort = savedEnum("discovery_sort", ClipSort.RANK),
        sfm = savedEnum("discovery_sfm", SfmCompileBoard.LATEST),
    )

    internal fun saveDiscoverySelection(value: DiscoverySelection) {
        prefs.edit().putString("discovery_source", value.source.name)
            .putString("discovery_idol", value.idol.name).putString("discovery_clips", value.clips.name)
            .putString("discovery_sort", value.sort.name).putString("discovery_sfm", value.sfm.name).apply()
    }

    fun getSavedRange(): FeedRange =
        FeedRange.fromCode(prefs.getString("wf_range", FeedRange.FOR_YOU.code))

    fun saveRange(range: FeedRange) {
        prefs.edit().putString("wf_range", range.code).apply()
    }

    fun getSavedSort(): WaterfallSort =
        WaterfallSort.fromCode(prefs.getString("wf_sort", WaterfallSort.DEFAULT.code))

    fun saveSort(sort: WaterfallSort) {
        prefs.edit().putString("wf_sort", sort.code).apply()
    }

    fun getSavedMinDuration(): Int = prefs.getInt("wf_min_dur", 0)

    fun saveMinDuration(seconds: Int) {
        prefs.edit().putInt("wf_min_dur", seconds.coerceAtLeast(0)).apply()
    }

    fun getSavedOnlyUndownloaded(): Boolean = prefs.getBoolean("wf_only_undownloaded", false)

    fun saveOnlyUndownloaded(enabled: Boolean) {
        prefs.edit().putBoolean("wf_only_undownloaded", enabled).apply()
    }

    private inline fun <reified T : Enum<T>> savedEnum(key: String, fallback: T): T {
        val name = prefs.getString(key, null)
        return enumValues<T>().firstOrNull { it.name == name } ?: fallback
    }

    fun seenFilter() = savedEnum("seen_filter", SeenFilter.WATCHED)
    fun seenPeriod() = savedEnum("seen_period", SeenPeriod.WEEK)
    fun saveSeenFilter(filter: SeenFilter, period: SeenPeriod) {
        prefs.edit().putString("seen_filter", filter.name).putString("seen_period", period.name).apply()
    }

    fun localSort() = savedEnum("local_sort", LocalSort.TIME_DESC)
    fun saveLocalSort(value: LocalSort) { prefs.edit().putString("local_sort", value.name).apply() }

    fun getPlayerPrefs(): PlayerPrefs = PlayerPrefs(
        resumePolicy = savedEnum("resume_policy", ResumePolicy.AUTO),
        holdSpeed = prefs.getFloat("hold_speed", 2f).takeIf { it in HOLD_SPEEDS } ?: 2f,
        muted = prefs.getBoolean("player_muted", false),
        mode = savedEnum("player_mode", if (prefs.getBoolean("player_loop", true)) PlayMode.ONE else PlayMode.ORDERED),
        portraitFit = savedEnum("portrait_fit", VideoFit.FIT),
        landscapeFit = savedEnum("landscape_fit", VideoFit.FIT),
        seekGesture = prefs.getBoolean("seek_gesture", true),
        brightnessGesture = prefs.getBoolean("brightness_gesture", true),
        volumeGesture = prefs.getBoolean("volume_gesture", true),
        zoomGesture = prefs.getBoolean("zoom_gesture", true),
        sensitivity = prefs.getFloat("gesture_sensitivity", 1f).coerceIn(.5f, 2f),
        wifiOnly = prefs.getBoolean("wifi_only", false),
        playbackRate = prefs.getFloat("player_rate", 1f).let {
            if (it in PLAYBACK_SPEEDS) it else 1f
        },
    )

    fun savePlayerPrefs(p: PlayerPrefs) {
        prefs.edit()
            .putString("resume_policy", p.resumePolicy.name)
            .putFloat("hold_speed", p.holdSpeed)
            .putBoolean("player_muted", p.muted)
            .putString("player_mode", p.mode.name)
            .putString("portrait_fit", p.portraitFit.name)
            .putString("landscape_fit", p.landscapeFit.name)
            .putBoolean("seek_gesture", p.seekGesture)
            .putBoolean("brightness_gesture", p.brightnessGesture)
            .putBoolean("volume_gesture", p.volumeGesture)
            .putBoolean("zoom_gesture", p.zoomGesture)
            .putFloat("gesture_sensitivity", p.sensitivity)
            .putBoolean("wifi_only", p.wifiOnly)
            .putFloat("player_rate", p.playbackRate)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "tw_downloader"
        private const val SITE_ORIGIN = "https://pektino.com"
        private const val MEDIA_API_URL = "$SITE_ORIGIN/api/media"
        private const val PROBE_TIMEOUT_SEC = 10L
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"

        private val PAGE_PARAM_REGEX = Regex("(?:[?&]|&amp;)page=(\\d+)")
        private val INITIAL_ITEMS_KEY_REGEX = Regex("\"(?:initialItems|items|movies|videos)\"\\s*:\\s*\\[")
        private val URL_CD_REGEX = Regex("^[A-Za-z0-9_-]{6,32}$")
        private val HANDLE_REGEX = Regex("^[A-Za-z0-9_]{1,30}$")
        private val X_POST_URL_REGEX =
            Regex("https?://(?:x|twitter)\\.com/([A-Za-z0-9_]{1,30})/status/(\\d+)", RegexOption.IGNORE_CASE)
        private val X_PROFILE_PATH_REGEX = Regex("^/([A-Za-z0-9_]{1,30})(?:/|$)")
        private val X_HOSTS = setOf(
            "x.com", "www.x.com", "mobile.x.com",
            "twitter.com", "www.twitter.com", "mobile.twitter.com",
        )
        private val RESERVED_X_PATHS = setOf(
            "i", "intent", "home", "share", "search", "hashtag", "explore",
            "messages", "settings", "notifications", "compose", "login", "signup",
        )
    }
}
