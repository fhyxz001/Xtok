package com.tw.downloader.data.download

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.NasCipher
import com.tw.downloader.data.network.readResponse
import java.io.IOException
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val XTOK_NAS_SOURCE = "xtok-nas"
private val videoIdPattern = Regex("[A-Za-z0-9_-]{1,100}")
private val mediaHosts = setOf("video.twimg.com", "pektino.com", "www.pektino.com")
private val json = Json { ignoreUnknownKeys = true }

internal fun nasServiceAddress(input: String): HttpUrl? {
    val value = input.trim()
    val explicit = value.contains("://")
    val parsed = (if (explicit) value else "http://$value").toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.query != null ||
        parsed.fragment != null || parsed.encodedPath != "/") return null
    if (parsed.scheme == "http" && !privateLanHost(parsed.host)) return null
    val hasPort = value.substringAfter("://").substringBefore('/').let { authority ->
        authority.substringAfterLast(']').contains(':')
    }
    return if (!explicit && !hasPort) parsed.newBuilder().port(2617).build() else parsed
}

private fun privateLanHost(host: String): Boolean {
    if (host == "localhost" || host == "::1") return true
    val octets = host.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
    return octets.size == 4 && (octets[0] in listOf(10, 127) ||
        octets[0] == 192 && octets[1] == 168 || octets[0] == 172 && octets[1] in 16..31)
}

internal fun canDownloadOnNas(entry: VideoEntry): Boolean {
    if (entry.provider != "pektino" || entry.isLocal || entry.isNas || !videoIdPattern.matches(entry.id)) return false
    val url = entry.src.takeIf { it.length <= 2048 }?.toHttpUrlOrNull() ?: return false
    return url.scheme == "https" && url.port == 443 && url.host in mediaHosts &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
        url.encodedPath.endsWith(".mp4", ignoreCase = true)
}

@Serializable
internal data class NasDownloadTask(val id: String, val title: String, val status: String,
                                    val error: String = "", val playable: Boolean = false) {
    val label get() = when (status) {
        "pending" -> "排队中"
        "running" -> "NAS 下载中"
        "success" -> "已保存到 NAS"
        "failed" -> "失败"
        else -> "等待 NAS 更新"
    }
}

@Serializable
private data class Capabilities(val version: Int, val sources: List<String>)
@Serializable
private data class TaskList(val tasks: List<NasDownloadTask>)
@Serializable
private data class Submit(@SerialName("request_id") val requestId: String,
                          @SerialName("video_id") val videoId: String, val title: String, val url: String)
@Serializable
private data class ApiError(val detail: String = "")
private class NasApiException(message: String) : IOException(message)

internal class NasDownloadClient(context: Context) {
    private val prefs = context.getSharedPreferences("xtok_remote_download", Context.MODE_PRIVATE)
    private val cipher = NasCipher()
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()

    var address by mutableStateOf(prefs.getString("address", "").orEmpty())
        private set
    var preferred by mutableStateOf(prefs.getBoolean("preferred", false))
        private set
    var tasks by mutableStateOf(emptyList<NasDownloadTask>())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    private var submitting = mutableSetOf<String>()
    private var generation by mutableStateOf(0)
    val connectionVersion get() = generation

    private fun token(endpoint: HttpUrl): String = try {
        val secret = prefs.getString("secret", null) ?: error("missing token")
        cipher.decryptSecret(binding(endpoint), secret)
    } catch (_: Exception) {
        throw NasApiException("无法读取 NAS 密钥，请在连接设置中重新输入")
    }

    private fun binding(endpoint: HttpUrl) = "xtok-remote-download:v1:$endpoint"
    private fun endpoint() = nasServiceAddress(address) ?: throw NasApiException("请先配置 NAS 下载服务")
    private fun HttpUrl.route(vararg extra: String): HttpUrl = newBuilder()
        .addPathSegment("api").addPathSegment("xtok").apply { extra.forEach { addPathSegment(it) } }.build()

    suspend fun configure(rawAddress: String, enteredToken: String, makeDefault: Boolean) {
        val next = nasServiceAddress(rawAddress) ?: throw NasApiException("请输入 HTTPS 地址，或局域网 IPv4 地址（如 192.168.1.10:2617）")
        val secret = enteredToken.trim().ifEmpty {
            if (next == nasServiceAddress(address)) withContext(Dispatchers.IO) { token(next) } else ""
        }
        if (secret.length !in 24..512 || !secret.all { it.code in 33..126 })
            throw NasApiException("请输入服务端配置的访问密钥（至少 24 位 ASCII 字符）")
        val caps = request<Capabilities>(next.route("capabilities"), secret)
        if (caps.version != 1 || "pektino" !in caps.sources) throw NasApiException("NAS 服务版本不兼容")
        withContext(Dispatchers.IO) {
            val encrypted = cipher.encryptSecret(binding(next), secret)
            if (!prefs.edit().putString("address", next.toString()).putString("secret", encrypted)
                    .putBoolean("preferred", makeDefault).commit()) throw NasApiException("保存 NAS 配置失败")
        }
        address = next.toString()
        preferred = makeDefault
        generation++
        tasks = emptyList()
        error = ""
    }

    suspend fun refresh() {
        if (loading || address.isBlank()) return
        val version = generation
        loading = true
        try {
            val endpoint = endpoint()
            val result = request<TaskList>(endpoint.route("downloads"), withContext(Dispatchers.IO) { token(endpoint) })
            if (version == generation) {
                tasks = result.tasks
                error = ""
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (version == generation) error = userMessage(e)
        } finally {
            loading = false
        }
    }

    suspend fun submit(entry: VideoEntry): NasDownloadTask? {
        if (!canDownloadOnNas(entry)) throw NasApiException("首版只支持 Pektino 的 HTTPS MP4 直链")
        val endpoint = endpoint()
        val version = generation
        val key = "pending:$endpoint:${entry.id}"
        if (!submitting.add(key)) return null
        try {
            val (secret, requestId) = withContext(Dispatchers.IO) {
                val id = prefs.getString(key, null) ?: UUID.randomUUID().toString().also {
                    if (!prefs.edit().putString(key, it).commit()) throw NasApiException("无法保存下载请求，请重试")
                }
                token(endpoint) to id
            }
            val body = json.encodeToString(Submit.serializer(), Submit(requestId, entry.id, entry.title.take(300), entry.src))
            val task = request<NasDownloadTask>(endpoint.route("downloads"), secret, body)
            withContext(Dispatchers.IO) { prefs.edit().remove(key).commit() }
            if (version == generation) tasks = listOf(task) + tasks.filterNot { it.id == task.id }
            return task
        } finally {
            submitting.remove(key)
        }
    }

    fun video(task: NasDownloadTask): VideoEntry? {
        if (!task.playable || !videoIdPattern.matches(task.id)) return null
        val endpoint = nasServiceAddress(address) ?: return null
        return VideoEntry(id = "xtok-nas:${task.id}", src = endpoint.route("downloads", task.id, "file").toString(),
            title = task.title, provider = XTOK_NAS_SOURCE)
    }

    // A dedicated authenticated client rejects all origins and paths except this exact media URL.
    // Resolve the credential on the HTTP worker, not during composition. No redirect is followed.
    fun playbackClient(entry: VideoEntry): OkHttpClient? {
        if (entry.provider != XTOK_NAS_SOURCE) return null
        val endpoint = nasServiceAddress(address) ?: return null
        val id = entry.id.removePrefix("xtok-nas:")
        if (!entry.id.startsWith("xtok-nas:") || !videoIdPattern.matches(id)) return null
        val media = endpoint.route("downloads", id, "file")
        if (entry.src.toHttpUrlOrNull() != media) return null
        return client.newBuilder().readTimeout(30, TimeUnit.SECONDS).addInterceptor { chain ->
            val request = chain.request()
            if (request.url != media) throw IOException("Unexpected NAS media address")
            chain.proceed(request.newBuilder().header("Authorization", "Bearer ${token(endpoint)}").build())
        }.build()
    }

    private suspend inline fun <reified T> request(url: HttpUrl, token: String, body: String? = null): T =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url).header("Authorization", "Bearer $token")
            if (body != null) builder.post(body.toRequestBody("application/json".toMediaType()))
            client.newCall(builder.build()).readResponse { response ->
                val source = response.body?.source() ?: throw NasApiException("NAS 未返回数据")
                if (source.request(512 * 1024L + 1)) throw NasApiException("NAS 返回的数据过大")
                val data = source.readUtf8()
                if (!response.isSuccessful) throw NasApiException(when (response.code) {
                    401, 403 -> "密钥错误，或 NAS 尚未启用 Xtok 下载"
                    404 -> "NAS 镜像未提供 Xtok 下载接口，请更新容器"
                    503 -> "NAS 下载队列不可用，请检查容器和任务目录"
                    else -> runCatching { json.decodeFromString<ApiError>(data).detail }.getOrDefault("")
                        .take(160).ifBlank { "NAS 返回 HTTP ${response.code}" }
                })
                try { json.decodeFromString<T>(data) } catch (_: Exception) {
                    throw NasApiException("NAS 返回的接口数据不兼容")
                }
            }
        }

    fun userMessage(e: Exception) = if (e is NasApiException) e.message.orEmpty()
        else "无法连接或访问 NAS，请检查服务地址、网络和密钥"
}
