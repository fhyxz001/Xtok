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
import com.tw.downloader.data.nas.NasStore
import com.tw.downloader.data.nas.NasTaskList
import com.tw.downloader.data.nas.SERVICE_STORED
import com.tw.downloader.data.nas.ServiceMove
import com.tw.downloader.data.nas.SyncChange
import com.tw.downloader.data.nas.long
import com.tw.downloader.data.nas.mediaAddress
import com.tw.downloader.data.nas.mediaKey
import com.tw.downloader.data.nas.mediaKeyPattern
import com.tw.downloader.data.nas.nasFailure
import com.tw.downloader.data.nas.nasHttp
import com.tw.downloader.data.nas.nasJson
import com.tw.downloader.data.nas.nasServiceAddress
import com.tw.downloader.data.nas.sameOrigin
import com.tw.downloader.data.nas.signed
import com.tw.downloader.data.nas.taskAddress
import com.tw.downloader.data.nas.taskId
import com.tw.downloader.data.nas.text
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal const val XTOK_NAS_SOURCE = "xtok-nas"
internal const val NAS_ID = "xtok-nas:"

/**
 * The one way to make an entry for a file on the NAS, whether it comes from the library, a task or another device.
 * [VideoEntry.urlCd] carries the video ID, which is what likes, progress and sync know the video by everywhere.
 */
internal fun nasVideoEntry(id: String, src: String, poster: String, videoId: String, title: String, author: String): VideoEntry {
    val handle = author.trim().trimStart('@').take(64)
    return VideoEntry(id = id, src = src, poster = poster, title = title, tweetAccount = handle,
        authorUrl = if (handle.isEmpty()) "" else "https://x.com/$handle", urlCd = videoId, provider = XTOK_NAS_SOURCE)
}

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
    private val store = NasStore(context)
    private val changes = Mutex()
    private val cipher = NasCipher()
    private val media = nasHttp().newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
    private val lock = Any()
    @Volatile private var session: NasEndpoint? = null
    internal val links = NasLinks(api, ::openSession, { nasServiceAddress(address) })

    var address by mutableStateOf(store.serviceValue("address").orEmpty())
        private set
    /** Identifies one pairing, not an address: what was allowed for this NAS still holds after an IP change, and only then. */
    var linkId by mutableStateOf(store.serviceValue("link").orEmpty())
        private set
    var name by mutableStateOf(store.serviceValue("name").orEmpty())
        private set
    var capabilities by mutableStateOf(store.serviceValue("capabilities")?.let {
        runCatching { nasJson.decodeFromString(NasCapabilities.serializer(), it) }.getOrNull()
    } ?: NasCapabilities())
        private set
    var preferred by mutableStateOf(prefs.getBoolean("preferred", false))
        private set
    var preferCopies by mutableStateOf(prefs.getBoolean("prefer_copies", true))
        private set
    var relayAllowed by mutableStateOf(prefs.getBoolean("relay", true))
        private set
    private var listing by mutableStateOf(NasTaskList())
    private var loaded by mutableStateOf(false)
    val tasks: List<NasDownloadTask> get() = listing.tasks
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
    /** The list stops at 200 tasks while up to 300 can be active, so the total comes from the NAS. */
    val activeCount get() = maxOf(tasks.count { it.active }, listing.counts?.active ?: 0)
    val active get() = activeCount > 0
    /** A task that is no longer listed: removed from another device, or pushed out of the list after it ended. */
    fun ended(id: String) = loaded && listing.complete && tasks.none { it.id == id }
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
            cipher.decryptSecret(binding(base), checkNotNull(store.serviceValue("secret")))
        } catch (_: Exception) {
            // Not a refusal by the NAS, so nothing is marked as rejected and the stored key stays where it is.
            throw NasApiException("暂时读不到保存的 NAS 密钥，请解锁手机后重试。一直不行时再重新配对")
        }
        NasEndpoint(base, token).also { session = it }
    }

    suspend fun endpoint(): NasEndpoint = session ?: withContext(Dispatchers.IO) { openSession() }

    /** Not interrupted halfway: what is stored and what this session uses always change together. */
    private suspend fun save(move: ServiceMove, label: String, sameDevice: Boolean,
                             persist: (Map<String, String?>) -> Unit = store::saveService) = changes.withLock {
        if (move.version != generation) throw NasApiException("NAS 连接已变更，请重新检查地址")
        val next = move.next
        val caps = move.caps
        val title = if (next == null) "" else caps.name.ifBlank { label }.take(40)
        val link = if (next == null) "" else linkId.takeIf { sameDevice && it.isNotEmpty() } ?: UUID.randomUUID().toString()
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                persist(mapOf(
                    SERVICE_STORED to "1",
                    "service.address" to next?.base?.toString(),
                    "service.secret" to next?.let { cipher.encryptSecret(binding(it.base), it.token) },
                    "service.name" to next?.let { title }, "service.link" to next?.let { link },
                    "service.capabilities" to next?.let { nasJson.encodeToString(NasCapabilities.serializer(), caps) },
                ))
            }
            synchronized(lock) {
                session = next
                address = next?.base?.toString().orEmpty()
            }
            linkId = link
            name = title
            capabilities = caps
            links.clear()
            listing = NasTaskList()
            loaded = false
            error = ""
            rejected = false
            generation++
            Unit
        }
    }

    private fun compatible(caps: NasCapabilities) = caps.also {
        if (it.version != 1 || it.sources.isEmpty()) throw NasApiException("NAS 服务版本不兼容，请更新容器")
    }

    /**
     * The token is shown only once, so keep it even if the follow-up request fails.
     * [sameDevice]: the user confirmed that this is the NAS that was connected before.
     */
    suspend fun pair(base: HttpUrl, code: String, sameDevice: Boolean = false) {
        val version = generation
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(60)
        val reply = api.pair(base, code, device)
        if (reply.token.length !in 8..512 || !reply.token.all { it.code in 33..126 }) throw NasApiException("NAS 返回的密钥无效")
        val next = NasEndpoint(base, reply.token)
        val caps = try { compatible(api.capabilities(next)) } catch (e: NasApiException) { throw e } catch (_: IOException) {
            NasCapabilities(version = 1, apiLevel = 2, sources = setOf(PEKTINO, TWI_IDOL, TWI_CLIP, SFM_COMPILE))
        }
        save(ServiceMove(next, caps, version), reply.name, sameDevice)
    }

    /** For servers without pairing, or with XTOK_API_TOKEN set. A blank key keeps the saved one for the same address. */
    suspend fun connectWithKey(base: HttpUrl, key: String, sameDevice: Boolean = false) {
        val version = generation
        val same = base.sameOrigin(nasServiceAddress(address))
        val secret = key.trim().ifEmpty { if (same) endpoint().token else "" }
        if (secret.length !in 8..512 || (key.isNotBlank() && secret.length < 24) || !secret.all { it.code in 33..126 })
            throw NasApiException("请输入服务端配置的访问密钥（至少 24 位英文或数字）")
        val next = NasEndpoint(base, secret)
        // The same key at the same address is the same NAS. Any other key could be another one that took over the IP.
        val known = same && (key.isBlank() || runCatching { endpoint().token }.getOrNull() == secret)
        save(ServiceMove(next, compatible(api.capabilities(next)), version), "", sameDevice = sameDevice || known)
    }

    /** Encrypted before and not any more: the key would travel in the clear, so it has to be paired again. */
    fun downgrades(base: HttpUrl) = nasServiceAddress(address)?.isHttps == true && !base.isHttps

    /** Sends the saved key to [base]. The user must have confirmed this exact address and that it is the same NAS. */
    suspend fun prepareMove(base: HttpUrl): ServiceMove {
        val version = generation
        if (downgrades(base)) throw NasApiException("新地址没有加密，不能沿用原来的密钥，请重新配对", 401)
        val current = endpoint()
        if (version != generation) throw NasApiException("NAS 连接已变更，请重新检查地址")
        val next = NasEndpoint(base, current.token)
        return ServiceMove(next, compatible(api.capabilities(next)), version)
    }

    /** Commit the profile, linked connections and sealed service together, not in two journaled steps. */
    suspend fun complete(move: ServiceMove, persist: (Map<String, String?>) -> Unit) =
        save(move, name, sameDevice = true, persist = persist)

    fun prepareDisconnect() = ServiceMove(null, NasCapabilities(), generation)
    suspend fun disconnect() = save(prepareDisconnect(), "", sameDevice = false)

    /** Learns about a server update or a changed port. Silent when the phone is simply away from home. */
    suspend fun refreshCapabilities() {
        if (!connected) return
        val version = generation
        try {
            val caps = compatible(api.capabilities(endpoint()))
            changes.withLock {
                if (version != generation) return
                rejected = false
                if (caps == capabilities) return
                capabilities = caps
                if (caps.name.isNotBlank()) name = caps.name.take(40)
                store.updateServiceInfo(name, nasJson.encodeToString(NasCapabilities.serializer(), caps))
            }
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
                    listing = result
                    loaded = true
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
            if (version == generation) listing = listing.copy(tasks = listOf(task) + tasks.filterNot { it.id == task.id })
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
            try { send(endpoint()) } catch (e: NasApiException) {
                // 409: the task moved on while the user decided, for example a cancel that came after the last byte.
                // The NAS explains why; show that with the state it has now instead of guessing one.
                if (e.code == 409 || e.code == 404) refresh()
                throw e
            }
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
        if (!task.playable || !videoIdPattern.matches(task.id)) return null
        val key = task.mediaKey ?: return nasVideoEntry(NAS_ID + task.id, taskAddress(task.id), "", task.id, task.title, task.author)
        return video(NasMediaItem(key = key, id = task.id, title = task.title, author = task.author))
    }

    fun video(item: NasMediaItem): VideoEntry? {
        if (!mediaKeyPattern.matches(item.key)) return null
        return nasVideoEntry(NAS_ID + item.key, mediaAddress(item.key), mediaAddress(item.key, cover = true), item.id,
            item.title.ifBlank { item.id }, item.author).copy(durationSec = item.duration?.takeIf { it > 0 },
            tweetUrl = item.sourceUrl.takeIf { it.startsWith("https://") }.orEmpty())
    }

    /** A synced item that exists only as a file on the NAS. */
    fun video(change: SyncChange): VideoEntry? = video(NasMediaItem(
        key = change.text("media_key"), id = change.key, title = change.text("title").take(500), author = change.text("author"),
        sourceUrl = change.text("source_url"), duration = change.long("duration").takeIf { it > 0 }))

    /** The cover of a task, which the NAS relays from the source until it has stored the video. */
    fun cover(task: NasDownloadTask): String = video(task)?.poster?.ifEmpty { null }
        ?: nasServiceAddress(address)?.signed(task.coverUrl)?.toString().orEmpty()

    /**
     * A dedicated client answers only for this one video, whatever address the entry was saved with. Address and key
     * come from one session, on the HTTP worker. A client made for an earlier connection stops working instead of
     * bringing the key of the new one to the old address. No redirect is followed.
     */
    fun playbackClient(entry: VideoEntry): OkHttpClient? {
        if (entry.provider != XTOK_NAS_SOURCE || !connected) return null
        val source = entry.src.toHttpUrlOrNull() ?: return null
        val key = mediaKey(source)
        val task = taskId(source)
        if (key == null && task == null) return null
        val version = generation
        return media.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url != source) throw IOException("Unexpected NAS media address")
            val nas = openSession()
            if (version != generation) throw IOException("The NAS connection was changed")
            if (task == null) links.open(chain)
            else chain.proceed(request.newBuilder().url(api.legacyFile(nas.base, task))
                .header("Authorization", "Bearer ${nas.token}").build())
        }.build()
    }

    fun userMessage(e: Exception): String = nasFailure(e)
}
