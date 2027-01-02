package com.tw.downloader.data.nas

import com.tw.downloader.data.model.NasVideo
import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Unknown fields are ignored and nulls fall back to defaults, so newer servers stay readable. */
internal val nasJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
private val explicitJson = Json { encodeDefaults = true }

internal const val LIBRARY_PAGE_SIZE = 30

internal class NasApiException(message: String, val code: Int = 0) : IOException(message)

/** Where to send a request and what proves who we are. Never log or display the token. */
internal class NasEndpoint(val base: HttpUrl, val token: String) {
    override fun toString() = "NasEndpoint($base)"
}

@Serializable
internal data class NasHello(
    val service: String = "", val version: Int = 1, @SerialName("api_level") val apiLevel: Int = 1,
    val name: String = "", val enabled: Boolean = true, val pairing: Boolean = false,
)

@Serializable
private data class PairRequest(val code: String, val device: String, val platform: String)

@Serializable
internal data class PairReply(val token: String, @SerialName("device_id") val deviceId: String = "", val name: String = "")

@Serializable
internal data class NasServiceHint(
    val port: Int = 0, val tls: Boolean = false, @SerialName("base_path") val basePath: String = "", val share: String = "",
)

@Serializable
internal data class NasServices(
    val webdav: NasServiceHint? = null, val smb: NasServiceHint? = null, val openlist: NasServiceHint? = null,
)

/** Servers from before api_level 2 only report the version and sources; every newer entry point stays hidden. */
@Serializable
internal data class NasCapabilities(
    val version: Int = 0, @SerialName("api_level") val apiLevel: Int = 1, val name: String = "",
    val sources: Set<String> = emptySet(), val features: Set<String> = emptySet(),
    @SerialName("max_batch") val maxBatch: Int = 100, val services: NasServices? = null,
)

@Serializable
internal data class NasDownloadTask(
    val id: String, val title: String = "", val status: String = "", val error: String = "",
    val playable: Boolean = false, val source: String = "", val author: String = "",
    val received: Long = 0L, val total: Long? = null, val progress: Double? = null, val speed: Long = 0L,
    val size: Long? = null, @SerialName("created_at") val createdAt: Long = 0L, @SerialName("updated_at") val updatedAt: Long = 0L,
    @SerialName("media_key") val mediaKey: String? = null, @SerialName("cover_url") val coverUrl: String? = null,
) {
    val active get() = status == "pending" || status == "running"
    val label get() = when (status) {
        "pending" -> "排队中"
        "running" -> "NAS 下载中"
        "success" -> "已保存到 NAS"
        "failed" -> "失败"
        "canceled" -> "已取消"
        else -> "等待 NAS 更新"
    }

    /** Null while the size is unknown: show an indeterminate bar instead of a made-up percentage. */
    val fraction: Float? get() = when {
        status == "success" -> 1f
        progress != null -> progress.toFloat().coerceIn(0f, 1f)
        total != null && total > 0 -> (received.toFloat() / total).coerceIn(0f, 1f)
        else -> null
    }
}

@Serializable
internal data class NasTaskCounts(
    val pending: Int = 0, val running: Int = 0, val success: Int = 0, val failed: Int = 0, val canceled: Int = 0,
) {
    val active get() = pending + running
}

/** At most 200 tasks, the active ones first. [counts] covers all of them; older servers do not send it. */
@Serializable
internal data class NasTaskList(val tasks: List<NasDownloadTask> = emptyList(), val counts: NasTaskCounts? = null) {
    /** Whether every active task is in [tasks], so that a missing one has certainly ended. */
    val complete get() = counts?.let { all -> tasks.count { it.active } >= all.active } ?: (tasks.size < 200 || tasks.any { !it.active })
}

@Serializable
private data class BatchRequest(val items: List<NasVideo>)

@Serializable
internal data class NasBatchItem(
    @SerialName("video_id") val videoId: String = "", val ok: Boolean = false, val task: NasDownloadTask? = null,
    val error: String = "",
)

@Serializable
private data class BatchReply(val results: List<NasBatchItem> = emptyList())

@Serializable
internal data class NasMediaItem(
    val key: String, val id: String = "", val title: String = "", val author: String = "", val source: String = "",
    @SerialName("source_url") val sourceUrl: String = "", val duration: Long? = null, val size: Long = 0L,
    @SerialName("added_at") val addedAt: Long = 0L, @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("stream_url") val streamUrl: String? = null,
)

@Serializable
internal data class NasMediaPage(
    val items: List<NasMediaItem> = emptyList(), val page: Int = 1,
    @SerialName("has_next") val hasNext: Boolean = false, val total: Int = 0,
)

@Serializable
private data class ExistsRequest(val ids: List<String>)

@Serializable
private data class ExistsReply(val existing: Map<String, String> = emptyMap())

@Serializable
internal data class NasChoice(val id: String, val label: String = "")

@Serializable
internal data class NasSourceInfo(
    val id: String, val label: String = "", val ranges: List<NasChoice> = emptyList(), val sorts: List<NasChoice> = emptyList(),
)

@Serializable
private data class SourceList(val sources: List<NasSourceInfo> = emptyList())

@Serializable
internal data class NasFeedVideo(
    val id: String, val source: String = "", @SerialName("clip_id") val clipId: String = "", val title: String = "",
    val url: String, val thumbnail: String = "", val author: String = "", @SerialName("author_url") val authorUrl: String = "",
    @SerialName("source_url") val sourceUrl: String = "", @SerialName("url_cd") val urlCd: String = "",
    val duration: Long? = null, @SerialName("play_count") val playCount: Long? = null,
    @SerialName("favorite_count") val favoriteCount: Long? = null,
    @SerialName("likes_estimated") val likesEstimated: Boolean = false,
    @SerialName("comment_count") val commentCount: Long? = null, @SerialName("posted_at") val postedAt: String = "",
    @SerialName("relay_url") val relayUrl: String? = null, @SerialName("relay_thumbnail") val relayThumbnail: String? = null,
    @SerialName("media_key") val mediaKey: String? = null,
)

@Serializable
internal data class NasFeedPage(
    val items: List<NasFeedVideo> = emptyList(), val page: Int = 1, @SerialName("has_next") val hasNext: Boolean = false,
)

@Serializable
private data class SignRequest(val urls: List<String>)

@Serializable
private data class SignReply(val urls: Map<String, String> = emptyMap())

@Serializable
internal data class SyncChange(
    val kind: String, val key: String, @SerialName("updated_at") val updatedAt: Long,
    val deleted: Boolean = false, val data: JsonObject = JsonObject(emptyMap()),
)

@Serializable
private data class SyncRequest(val cursor: Long, val changes: List<SyncChange>)

@Serializable
internal data class SyncRefusal(val kind: String = "", val key: String = "", val error: String = "")

@Serializable
internal data class SyncReply(
    val cursor: Long, val changes: List<SyncChange> = emptyList(), @SerialName("has_more") val hasMore: Boolean = false,
    val rejected: List<SyncRefusal> = emptyList(),
    /** The clock of the NAS in seconds, from the Date header. 0: unknown. */
    @Transient val serverTime: Long = 0L,
)

@Serializable
internal data class NasScheduler(
    val enabled: Boolean = false, val running: Boolean = false, @SerialName("last_run_time") val lastRun: JsonElement? = null,
    @SerialName("last_result") val lastResult: JsonElement? = null, @SerialName("next_run_time") val nextRun: JsonElement? = null,
    val progress: NasRunProgress? = null,
)

/** Display only. Accept text as well as a number so an odd field cannot hide the whole status card. */
internal fun JsonElement?.plainText(): String =
    (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.trim().orEmpty()

internal fun JsonElement?.clockText(): String {
    val text = plainText()
    val seconds = text.toDoubleOrNull()?.toLong() ?: return text
    return if (seconds <= 0) "" else SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(seconds * 1000))
}

@Serializable
internal data class NasRunProgress(val total: Int = 0, val done: Int = 0)

@Serializable
internal data class NasDisk(val free: Long = 0L, val total: Long = 0L)

@Serializable
internal data class NasQueueCount(val pending: Int = 0, val running: Int = 0, val failed: Int = 0)

@Serializable
internal data class NasLibraryCount(val count: Int = 0, val size: Long = 0L)

@Serializable
internal data class NasStatus(
    val scheduler: NasScheduler? = null, val disk: NasDisk? = null, val queue: NasQueueCount? = null,
    val library: NasLibraryCount? = null,
)

@Serializable
private data class ApiError(val detail: String = "")

/** Direct LAN transport: no phone proxy, no redirects, no silent retries of a submitted download. */
internal fun nasHttp(): OkHttpClient = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .connectTimeout(5, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS).build()

/** One method per route in XTOK_API.md. Callers own retries, state and which features the server has. */
internal class NasApi(private val http: OkHttpClient = nasHttp()) {
    private fun HttpUrl.route(vararg path: String): HttpUrl = newBuilder()
        .addPathSegment("api").addPathSegment("xtok").apply { path.forEach { addPathSegment(it) } }.build()

    private fun NasEndpoint.request(vararg path: String, query: Map<String, String> = emptyMap()): Request.Builder {
        val url = base.route(*path).newBuilder().apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build()
        return Request.Builder().url(url).header("Authorization", "Bearer $token")
    }

    private fun json(text: String): RequestBody = text.toRequestBody("application/json; charset=utf-8".toMediaType())
    private val empty get() = json("{}")

    private fun body(response: Response, limit: Long): String {
        val source = response.body?.source() ?: throw NasApiException("NAS 未返回数据", response.code)
        if (source.request(limit + 1)) throw NasApiException("NAS 返回的数据过大", response.code)
        val text = source.readUtf8()
        if (!response.isSuccessful) throw NasApiException(failure(response.code, text), response.code)
        return text
    }

    private fun failure(code: Int, text: String): String {
        val detail = runCatching { nasJson.decodeFromString(ApiError.serializer(), text).detail }.getOrDefault("").trim()
        if (detail.isNotEmpty() && detail != "Not Found" && detail != "Method Not Allowed") return detail.take(160)
        return when (code) {
            401, 403 -> "密钥已失效，或这台手机被网页后台移除，请重新配对"
            404, 405 -> "NAS 服务端版本较旧，没有这个功能，请更新容器"
            429 -> "NAS 正忙，请稍后再试"
            503 -> "NAS 下载队列不可用，请检查容器和任务目录"
            else -> "NAS 返回 HTTP $code"
        }
    }

    private fun <T> parse(response: Response, type: DeserializationStrategy<T>, limit: Long): T {
        val text = body(response, limit)
        return try { nasJson.decodeFromString(type, text) } catch (_: Exception) {
            throw NasApiException("NAS 返回的接口数据不兼容，请更新 App 或 NAS 服务端")
        }
    }

    // The NAS may have to fetch a whole listing through its own proxy before it can answer.
    private val patient by lazy { http.newBuilder().readTimeout(45, TimeUnit.SECONDS).build() }

    private suspend fun <T> call(request: Request, type: DeserializationStrategy<T>, limit: Long = LIMIT,
                                 client: OkHttpClient = http): T =
        withContext(Dispatchers.IO) { client.newCall(request).readResponse { parse(it, type, limit) } }

    private suspend fun send(request: Request) {
        withContext(Dispatchers.IO) { http.newCall(request).readResponse { body(it, LIMIT) } }
    }

    // ── Pairing. These two are public: no credential may be attached. ──

    suspend fun hello(base: HttpUrl): NasHello = call(Request.Builder().url(base.route("hello")).build(), NasHello.serializer())

    /** An api_level 1 server has no /hello, but still answers its token check with the same error shape. */
    suspend fun isLegacyService(base: HttpUrl): Boolean = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(base.route("capabilities")).build()).readResponse { it.code == 401 || it.code == 503 }
    }

    suspend fun pair(base: HttpUrl, code: String, device: String): PairReply = call(
        Request.Builder().url(base.route("pair"))
            .post(json(nasJson.encodeToString(PairRequest.serializer(), PairRequest(code, device, "android")))).build(),
        PairReply.serializer())

    suspend fun capabilities(nas: NasEndpoint): NasCapabilities = call(nas.request("capabilities").build(), NasCapabilities.serializer())

    // ── Downloads ──

    suspend fun submit(nas: NasEndpoint, video: NasVideo): NasDownloadTask = call(
        nas.request("downloads").post(json(nasJson.encodeToString(NasVideo.serializer(), video))).build(), NasDownloadTask.serializer())

    suspend fun submitBatch(nas: NasEndpoint, videos: List<NasVideo>): List<NasBatchItem> = call(
        nas.request("downloads", "batch").post(json(nasJson.encodeToString(BatchRequest.serializer(), BatchRequest(videos)))).build(),
        BatchReply.serializer(), LARGE).results

    suspend fun tasks(nas: NasEndpoint): NasTaskList = call(nas.request("downloads").build(), NasTaskList.serializer(), LARGE)
    suspend fun cancel(nas: NasEndpoint, id: String) = send(nas.request("downloads", id, "cancel").post(empty).build())
    suspend fun retry(nas: NasEndpoint, id: String) = send(nas.request("downloads", id, "retry").post(empty).build())
    suspend fun forget(nas: NasEndpoint, id: String) = send(nas.request("downloads", id).delete().build())
    fun legacyFile(base: HttpUrl, id: String): HttpUrl = base.route("downloads", id, "file")

    // ── Library ──

    suspend fun library(nas: NasEndpoint, page: Int, query: String, sort: String): NasMediaPage = call(
        nas.request("library", query = mapOf("page" to "$page", "page_size" to "$LIBRARY_PAGE_SIZE", "q" to query, "sort" to sort)).build(),
        NasMediaPage.serializer(), LARGE)

    private fun itemRequest(nas: NasEndpoint, key: String) = nas.request("library", key).build()
    suspend fun media(nas: NasEndpoint, key: String): NasMediaItem = call(itemRequest(nas, key), NasMediaItem.serializer())

    /** For OkHttp interceptors, which already run on a worker thread. */
    fun mediaBlocking(nas: NasEndpoint, key: String): NasMediaItem =
        http.newCall(itemRequest(nas, key)).execute().use { parse(it, NasMediaItem.serializer(), LIMIT) }

    suspend fun deleteMedia(nas: NasEndpoint, key: String) = send(nas.request("library", key).delete().build())

    suspend fun exists(nas: NasEndpoint, ids: List<String>): Map<String, String> = call(
        nas.request("exists").post(json(nasJson.encodeToString(ExistsRequest.serializer(), ExistsRequest(ids)))).build(),
        ExistsReply.serializer()).existing

    // ── Feeds and relay ──

    suspend fun sources(nas: NasEndpoint): List<NasSourceInfo> = call(nas.request("sources").build(), SourceList.serializer()).sources

    suspend fun feed(nas: NasEndpoint, query: Map<String, String>): NasFeedPage =
        call(nas.request("feed", query = query).build(), NasFeedPage.serializer(), LARGE, patient)

    private fun signRequest(nas: NasEndpoint, urls: List<String>) =
        nas.request("relay", "sign").post(json(nasJson.encodeToString(SignRequest.serializer(), SignRequest(urls)))).build()

    suspend fun sign(nas: NasEndpoint, urls: List<String>): Map<String, String> =
        call(signRequest(nas, urls), SignReply.serializer()).urls

    fun signBlocking(nas: NasEndpoint, urls: List<String>): Map<String, String> =
        http.newCall(signRequest(nas, urls)).execute().use { parse(it, SignReply.serializer(), LIMIT) }.urls

    // ── Sync and status ──

    suspend fun sync(nas: NasEndpoint, cursor: Long, changes: List<SyncChange>): SyncReply {
        val request = nas.request("sync").post(json(explicitJson.encodeToString(SyncRequest.serializer(), SyncRequest(cursor, changes)))).build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).readResponse { response ->
                val clock = response.headers.getDate("Date")?.time ?: 0L
                parse(response, SyncReply.serializer(), SYNC).copy(serverTime = clock / 1000)
            }
        }
    }

    suspend fun status(nas: NasEndpoint): NasStatus = call(nas.request("status").build(), NasStatus.serializer())
    suspend fun runNow(nas: NasEndpoint) = send(nas.request("run-now").post(empty).build())

    companion object {
        private const val LIMIT = 512 * 1024L
        private const val LARGE = 4 * 1024 * 1024L
        private const val SYNC = 8 * 1024 * 1024L
    }
}

/** Signed links are relative. Accept only this server's own API paths. */
internal fun HttpUrl.signed(path: String?): HttpUrl? = path?.let { resolve(it) }?.takeIf {
    it.scheme == scheme && it.host == host && it.port == port && it.encodedPath.startsWith("/api/xtok/")
}

/** What went wrong and what to do next, without leaking an address, path or credential into the message. */
internal fun nasFailure(error: Throwable): String = when {
    error is NasApiException || error is CleartextException -> error.message.orEmpty()
    error is SocketTimeoutException -> "连接超时。请确认 NAS 已开机，手机和 NAS 在同一个局域网"
    error is UnknownHostException -> "找不到这个地址，请检查是否输错"
    error is NoRouteToHostException -> "手机到不了这个地址，请连接家里的 Wi-Fi 后重试"
    error is ConnectException -> "NAS 拒绝了连接。请检查服务是否启动、端口是否正确"
    error is SSLException -> "HTTPS 证书不受信任。请改用 HTTP 端口，或给 NAS 换成受信任的证书"
    error is IOException -> "连接中断，请检查网络后重试"
    else -> "操作失败，请重试"
}
