package com.tw.downloader.data.download

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.model.PEKTINO
import com.tw.downloader.data.model.TWI_IDOL
import com.tw.downloader.data.model.TWI_CLIP
import com.tw.downloader.data.model.SFM_COMPILE
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.nasVideo
import com.tw.downloader.data.model.videoIdPattern
import com.tw.downloader.data.nas.NasApi
import com.tw.downloader.data.nas.NasApiException
import com.tw.downloader.data.nas.NasCapabilities
import com.tw.downloader.data.nas.NasCipher
import com.tw.downloader.data.nas.NasDownloadTask
import com.tw.downloader.data.nas.NasEndpoint
import com.tw.downloader.data.nas.NasLinks
import com.tw.downloader.data.nas.NasMediaItem
import com.tw.downloader.data.nas.SyncChange
import com.tw.downloader.data.nas.long
import com.tw.downloader.data.nas.mediaAddress
import com.tw.downloader.data.nas.mediaKey
import com.tw.downloader.data.nas.mediaKeyPattern
import com.tw.downloader.data.nas.nasFailure
import com.tw.downloader.data.nas.nasHttp
import com.tw.downloader.data.nas.nasJson
import com.tw.downloader.data.nas.nasServiceAddress
import com.tw.downloader.data.nas.text
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal const val XTOK_NAS_SOURCE = "xtok-nas"
private const val NAS_ID = "xtok-nas:"

/** Whether any NAS could download this. What the connected one supports is [NasDownloadClient.accepts]. */
internal fun canDownloadOnNas(entry: VideoEntry): Boolean = entry.nasVideo() != null

internal data class NasPush(val queued: List<String> = emptyList(), val existing: Int = 0, val skipped: Int = 0,
                            val failed: Int = 0, val error: String = "") {
    val summary: String get() = listOfNotNull(
        if (queued.isNotEmpty()) "已推送 ${queued.size} 个到 NAS" else null,
        if (existing > 0) "$existing 个 NAS 已有" else null,
        if (skipped > 0) "$skipped 个不支持" else null,
        if (failed > 0) "$failed 个失败" + if (error.isBlank()) "" else "（$error）" else null,
    ).joinToString("，").ifEmpty { "没有可以推送到 NAS 的视频" }
}

/** The one connection to the NAS service, shared by every screen. State is read and written on Main. */
internal class NasDownloadClient(context: Context, internal val api: NasApi = NasApi()) {
    private val prefs = context.getSharedPreferences("xtok_remote_download", Context.MODE_PRIVATE)
    private val cipher = NasCipher()
    private val media = nasHttp().newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
    private val lock = Any()
    @Volatile private var session: NasEndpoint? = null
    internal val links = NasLinks(api, ::openSession)

    var address by mutableStateOf(prefs.getString("address", "").orEmpty())
        private set
    var name by mutableStateOf(prefs.getString("name", "").orEmpty())
        private set
    var capabilities by mutableStateOf(prefs.getString("capabilities", null)?.let {
        runCatching { nasJson.decodeFromString(NasCapabilities.serializer(), it) }.getOrNull()
    } ?: NasCapabilities())
        private set
    var preferred by mutableStateOf(prefs.getBoolean("preferred", false))
        private set
    var preferCopies by mutableStateOf(prefs.getBoolean("prefer_copies", true))
        private set
    var relayAllowed by mutableStateOf(prefs.getBoolean("relay", true))
        private set
    var tasks by mutableStateOf(emptyList<NasDownloadTask>())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    /** The token was refused: only pairing again can fix this. */
    var rejected by mutableStateOf(false)
        private set
    /** Task IDs with a cancel, retry or delete on its way. */
    var working by mutableStateOf(emptySet<String>())
        private set
    private val submitting = mutableSetOf<String>()
    private var generation by mutableStateOf(0)
    private val refreshing = Mutex()

    val connectionVersion get() = generation
    val connected get() = address.isNotBlank()
    val active get() = tasks.any { it.active }
    /** Identifies one pairing, not an address: sync continues where it was after an IP change. */
    val linkId: String get() = prefs.getString("link", "").orEmpty()
    val sources: Set<String> get() = capabilities.sources.ifEmpty { setOf(PEKTINO) }
    fun has(feature: String) = connected && feature in capabilities.features
    /** Before a NAS is connected every supported source is offered, which leads to the setup page. */
    fun accepts(entry: VideoEntry): Boolean = entry.nasVideo()?.let { !connected || it.source in sources } == true

    fun prefer(value: Boolean) { preferred = value; prefs.edit().putBoolean("preferred", value).apply() }
    fun allowCopies(value: Boolean) { preferCopies = value; prefs.edit().putBoolean("prefer_copies", value).apply() }
    fun allowRelay(value: Boolean) { relayAllowed = value; prefs.edit().putBoolean("relay", value).apply() }

    // ── Session ──

    private fun binding(base: HttpUrl) = "xtok-remote-download:v1:$base"

    private fun openSession(): NasEndpoint = synchronized(lock) {
        session?.let { return it }
        val base = nasServiceAddress(address) ?: throw NasApiException("请先连接 NAS 下载服务")
        val token = try {
            cipher.decryptSecret(binding(base), checkNotNull(prefs.getString("secret", null)))
        } catch (_: Exception) {
            throw NasApiException("无法读取保存的 NAS 密钥，请重新配对", 401)
        }
        NasEndpoint(base, token).also { session = it }
    }

    suspend fun endpoint(): NasEndpoint = session ?: withContext(Dispatchers.IO) { openSession() }

    private suspend fun save(next: NasEndpoint, caps: NasCapabilities, label: String, sameDevice: Boolean) {
        val title = caps.name.ifBlank { label }.take(40)
        val link = linkId.takeIf { sameDevice && it.isNotEmpty() } ?: UUID.randomUUID().toString()
        withContext(Dispatchers.IO) {
            val secret = cipher.encryptSecret(binding(next.base), next.token)
            val saved = prefs.edit().putString("address", next.base.toString()).putString("secret", secret)
                .putString("name", title).putString("link", link)
                .putString("capabilities", nasJson.encodeToString(NasCapabilities.serializer(), caps)).commit()
            if (!saved) throw NasApiException("保存 NAS 配置失败，请检查手机存储空间")
        }
        synchronized(lock) {
            session = next
            address = next.base.toString()
        }
        name = title
        capabilities = caps
        links.clear()
        tasks = emptyList()
        error = ""
        rejected = false
        generation++
    }

    private fun compatible(caps: NasCapabilities) = caps.also {
        if (it.version != 1 || it.sources.isEmpty()) throw NasApiException("NAS 服务版本不兼容，请更新容器")
    }

    /** The token is shown only once, so keep it even if the follow-up request fails. */
    suspend fun pair(base: HttpUrl, code: String) {
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(60)
        val reply = api.pair(base, code, device)
        if (reply.token.length !in 8..512 || !reply.token.all { it.code in 33..126 }) throw NasApiException("NAS 返回的密钥无效")
        val next = NasEndpoint(base, reply.token)
        val caps = try { compatible(api.capabilities(next)) } catch (e: NasApiException) { throw e } catch (_: IOException) {
            NasCapabilities(version = 1, apiLevel = 2, sources = setOf(PEKTINO, TWI_IDOL, TWI_CLIP, SFM_COMPILE))
        }
        save(next, caps, reply.name, sameDevice = false)
    }

    /** For servers without pairing, or with XTOK_API_TOKEN set. A blank key keeps the saved one for the same address. */
    suspend fun connectWithKey(base: HttpUrl, key: String) {
        val same = base == nasServiceAddress(address)
        val secret = key.trim().ifEmpty { if (same) endpoint().token else "" }
        if (secret.length !in 8..512 || (key.isNotBlank() && secret.length < 24) || !secret.all { it.code in 33..126 })
            throw NasApiException("请输入服务端配置的访问密钥（至少 24 位英文或数字）")
        val next = NasEndpoint(base, secret)
        save(next, compatible(api.capabilities(next)), "", sameDevice = same)
    }

    /** Sends the saved token to the new address. The user must have confirmed that it is the same NAS. */
    suspend fun move(base: HttpUrl) {
        if (base == nasServiceAddress(address)) return
        val next = NasEndpoint(base, endpoint().token)
        save(next, compatible(api.capabilities(next)), name, sameDevice = true)
    }

    fun disconnect() {
        prefs.edit().remove("address").remove("secret").remove("name").remove("link").remove("capabilities").apply()
        synchronized(lock) { session = null; address = "" }
        name = ""
        capabilities = NasCapabilities()
        links.clear()
        tasks = emptyList()
        error = ""
        rejected = false
        generation++
    }

    /** Learns about a server update or a changed port. Silent when the phone is simply away from home. */
    suspend fun refreshCapabilities() {
        if (!connected) return
        val version = generation
        try {
            val caps = compatible(api.capabilities(endpoint()))
            if (version != generation) return
            rejected = false
            if (caps == capabilities) return
            capabilities = caps
            if (caps.name.isNotBlank()) name = caps.name.take(40)
            prefs.edit().putString("name", name)
                .putString("capabilities", nasJson.encodeToString(NasCapabilities.serializer(), caps)).apply()
        } catch (e: CancellationException) {
            throw e
        } catch (e: NasApiException) {
            if (version == generation && (e.code == 401 || e.code == 403)) rejected = true
        } catch (_: IOException) {
            // Offline. The saved capabilities stay in use.
        }
    }

    // ── Tasks ──

    suspend fun refresh() {
        if (!connected) return
        refreshing.withLock {
            val version = generation
            loading = true
            try {
                val result = api.tasks(endpoint())
                if (version == generation) {
                    tasks = result
                    error = ""
                    rejected = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (version == generation) {
                    error = nasFailure(e)
                    rejected = e is NasApiException && e.code == 401
                }
            } finally {
                loading = false
            }
        }
    }

    suspend fun submit(entry: VideoEntry): NasDownloadTask? {
        val video = entry.nasVideo() ?: throw NasApiException("这个视频的地址不支持由 NAS 下载")
        if (video.source !in sources) throw NasApiException("NAS 服务端版本较旧，还不支持这个来源，请更新容器")
        val nas = endpoint()
        val version = generation
        val key = "pending:${nas.base}:${entry.id}"
        if (!submitting.add(key)) return null
        try {
            val requestId = withContext(Dispatchers.IO) {
                prefs.getString(key, null) ?: UUID.randomUUID().toString().also {
                    if (!prefs.edit().putString(key, it).commit()) throw NasApiException("无法保存下载请求，请重试")
                }
            }
            val task = api.submit(nas, video.copy(requestId = requestId))
            withContext(Dispatchers.IO) { prefs.edit().remove(key).commit() }
            if (version == generation) tasks = listOf(task) + tasks.filterNot { it.id == task.id }
            return task
        } finally {
            submitting.remove(key)
        }
    }

    /** One failure never stops the rest. Older servers take the same list one request at a time. */
    suspend fun push(entries: List<VideoEntry>): NasPush {
        val unique = entries.distinctBy { it.likeKey }
        val videos = unique.mapNotNull { entry -> entry.nasVideo()?.takeIf { it.source in sources } }.distinctBy { it.videoId }
        val skipped = unique.size - videos.size
        if (videos.isEmpty()) return NasPush(skipped = skipped)
        val nas = endpoint()
        val queued = mutableListOf<String>()
        var existing = 0
        var accepted = 0
        var problem = ""
        fun count(task: NasDownloadTask) {
            accepted++
            if (task.status == "success") existing++ else queued += task.id
        }
        val size = if (has("batch")) capabilities.maxBatch.coerceIn(1, 100) else 1
        for (chunk in videos.chunked(size)) {
            val items = chunk.map { it.copy(requestId = UUID.randomUUID().toString()) }
            try {
                if (size == 1) {
                    count(api.submit(nas, items.single()))
                } else {
                    for (result in api.submitBatch(nas, items)) {
                        val task = result.task
                        if (result.ok && task != null) count(task) else problem = result.error.take(60)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = nasFailure(e)
                // A rejected video is its own problem; anything else would fail the same way for the rest.
                if (e !is NasApiException || e.code != 400) break
            }
        }
        refresh()
        return NasPush(queued, existing, skipped, failed = videos.size - accepted, error = problem)
    }

    private suspend fun act(id: String, send: suspend (NasEndpoint) -> Unit) {
        if (id in working) return
        working = working + id
        try {
            send(endpoint())
            refresh()
        } finally {
            working = working - id
        }
    }

    suspend fun cancel(id: String) = act(id) { api.cancel(it, id) }
    suspend fun retry(id: String) = act(id) { api.retry(it, id) }
    suspend fun forget(id: String) = act(id) { api.forget(it, id) }

    /** Removes finished records only. The videos stay on the NAS. */
    suspend fun clearFinished() {
        val finished = tasks.filterNot { it.active }.map { it.id }
        val nas = endpoint()
        working = working + finished
        try {
            for (id in finished) try { api.forget(nas, id) } catch (e: NasApiException) { if (e.code != 404 && e.code != 409) throw e }
        } finally {
            working = working - finished.toSet()
            refresh()
        }
    }

    // ── Playback ──

    fun video(task: NasDownloadTask): VideoEntry? {
        val base = nasServiceAddress(address) ?: return null
        if (!task.playable || !videoIdPattern.matches(task.id)) return null
        val key = task.mediaKey?.takeIf(mediaKeyPattern::matches) ?: return VideoEntry(id = NAS_ID + task.id,
            src = api.legacyFile(base, task.id).toString(), title = task.title, provider = XTOK_NAS_SOURCE)
        return entry(base, key, task.title, task.author)
    }

    fun video(item: NasMediaItem): VideoEntry? {
        val base = nasServiceAddress(address) ?: return null
        if (!mediaKeyPattern.matches(item.key)) return null
        return entry(base, item.key, item.title.ifBlank { item.id }, item.author).copy(
            durationSec = item.duration?.takeIf { it > 0 }, tweetUrl = item.sourceUrl.takeIf { it.startsWith("https://") }.orEmpty())
    }

    /** A synced item that exists only as a file on the NAS. [VideoEntry.urlCd] keeps the ID it is synced under. */
    fun video(change: SyncChange): VideoEntry? = video(NasMediaItem(
        key = change.text("media_key"), id = change.key, title = change.text("title").take(500), author = change.text("author"),
        sourceUrl = change.text("source_url"), duration = change.long("duration").takeIf { it > 0 },
    ))?.copy(urlCd = change.key)

    private fun entry(base: HttpUrl, key: String, title: String, author: String): VideoEntry {
        val handle = author.trim().trimStart('@').take(64)
        return VideoEntry(id = NAS_ID + key, src = mediaAddress(base, key), poster = mediaAddress(base, key, cover = true),
            title = title, tweetAccount = handle, authorUrl = if (handle.isEmpty()) "" else "https://x.com/$handle",
            provider = XTOK_NAS_SOURCE)
    }

    // A dedicated client answers only for this one video, whatever address the entry was saved with.
    // The credential is resolved on the HTTP worker, not during composition. No redirect is followed.
    fun playbackClient(entry: VideoEntry): OkHttpClient? {
        if (entry.provider != XTOK_NAS_SOURCE) return null
        val base = nasServiceAddress(address) ?: return null
        val source = entry.src.toHttpUrlOrNull() ?: return null
        val key = mediaKey(source)
        val id = entry.id.removePrefix(NAS_ID)
        val file = if (videoIdPattern.matches(id)) api.legacyFile(base, id) else null
        if (key == null && (file == null || file.encodedPath != source.encodedPath)) return null
        return media.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url != source) throw IOException("Unexpected NAS media address")
            if (key != null || file == null) links.open(chain)
            else chain.proceed(request.newBuilder().url(file).header("Authorization", "Bearer ${openSession().token}").build())
        }.build()
    }

    fun userMessage(e: Exception): String = nasFailure(e)
}
