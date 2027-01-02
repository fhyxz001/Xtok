package com.tw.downloader.data.nas

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.local.SnapshotFile
import com.tw.downloader.data.model.NasVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

internal enum class SyncKind(val code: String, val label: String) {
    LIKE("like", "喜欢"), PROGRESS("progress", "播放进度"), LATER("later", "稍后再看"), AUTHOR("author", "关注与屏蔽");

    companion object {
        fun of(code: String) = entries.firstOrNull { it.code == code }
    }
}

internal val SyncChange.slot get() = "$kind:$key"

private const val MAX_VERSIONS = 6_000

/** Everything needed to continue after a restart. [versions] is when each item last changed on any device. */
@Serializable
internal data class SyncState(
    val link: String = "",
    val cursor: Long = 0L,
    val pulled: Set<String> = emptySet(),
    val pushed: Set<String> = emptySet(),
    val versions: Map<String, Long> = emptyMap(),
    val outbox: List<SyncChange> = emptyList(),
    val syncedAt: Long = 0L,
    val clockOffset: Long = 0L,
) {
    /** Strictly newer wins, so an echo of our own change does nothing. */
    fun accepts(change: SyncChange) = change.updatedAt > (versions[change.slot] ?: 0L)

    /**
     * Also accepts a server conflict correction for an item we just sent in this batch:
     * a differing same-second tie-break, or a timestamp clamped when this phone's clock ran ahead.
     */
    fun acceptsCorrection(change: SyncChange, sent: Map<String, SyncChange>, serverTime: Long = 0L): Boolean {
        if (accepts(change)) return true
        val mine = sent[change.slot] ?: return false
        val known = versions[change.slot] ?: 0L
        if (change.updatedAt == known && differsSemantically(change, mine)) return true
        return serverTime > 0L && mine.updatedAt > serverTime + CLOCK_SKEW_LIMIT && change.updatedAt <= serverTime + CLOCK_SKEW_LIMIT
    }

    fun applied(changes: List<SyncChange>): SyncState {
        if (changes.isEmpty()) return this
        val next = versions + changes.associate { it.slot to it.updatedAt }
        return copy(versions = if (next.size <= MAX_VERSIONS) next
            else next.entries.sortedByDescending { it.value }.take(MAX_VERSIONS * 3 / 4).associate { it.key to it.value })
    }

    /** One pending change per item: only the latest state matters to the other devices. */
    fun queue(changes: List<SyncChange>): SyncState {
        val slots = changes.mapTo(hashSetOf()) { it.slot }
        return applied(changes).copy(outbox = outbox.filterNot { it.slot in slots } + changes)
    }

    /** A newer edit made while the request was running stays queued. */
    fun sent(batch: List<SyncChange>): SyncState = copy(outbox = outbox - batch.toSet())
}

private const val CLOCK_SKEW_LIMIT = 300L

private fun differsSemantically(server: SyncChange, mine: SyncChange): Boolean {
    if (server.deleted != mine.deleted) return true
    return when (server.kind) {
        SyncKind.AUTHOR.code -> server.text("relation") != mine.text("relation")
        SyncKind.PROGRESS.code -> server.long("position_ms") != mine.long("position_ms") ||
            server.long("duration_ms") != mine.long("duration_ms") ||
            server.flag("finished") != mine.flag("finished")
        SyncKind.LIKE.code, SyncKind.LATER.code -> server.text("media_key") != mine.text("media_key") ||
            server.text("url") != mine.text("url")
        else -> server.data != mine.data
    }
}

// ── What a change carries ──

internal fun videoData(video: NasVideo, extra: Map<String, JsonPrimitive> = emptyMap()): JsonObject =
    JsonObject((nasJson.encodeToJsonElement(NasVideo.serializer(), video.copy(requestId = "")) as JsonObject) + extra)

internal fun SyncChange.video(): NasVideo? =
    runCatching { nasJson.decodeFromJsonElement(NasVideo.serializer(), data) }.getOrNull()?.takeIf { it.videoId == key }

internal fun SyncChange.long(name: String): Long = (data[name] as? JsonPrimitive)?.longOrNull ?: 0L
internal fun SyncChange.flag(name: String): Boolean = (data[name] as? JsonPrimitive)?.booleanOrNull == true
internal fun SyncChange.text(name: String): String = (data[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

/** The phone's own library. Implementations must not report these writes back as local changes. */
internal interface SyncLibrary {
    /** Everything that exists here, for the first sync of a kind. */
    suspend fun snapshot(kind: SyncKind, now: Long): List<SyncChange>
    /** Returns how many items are new to this phone. */
    suspend fun apply(kind: SyncKind, changes: List<SyncChange>): Int
}

/** Off until the user turns it on. In incognito mode nothing is recorded, sent or received. */
internal class NasSync(
    context: Context,
    private val client: NasDownloadClient,
    private val library: SyncLibrary,
    private val incognito: () -> Boolean,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val prefs = context.getSharedPreferences("nas_sync", Context.MODE_PRIVATE)
    private val file = SnapshotFile(context.noBackupFilesDir.resolve("nas-sync.json"), SyncState.serializer())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private val disk = Mutex()
    private val writes = Channel<Unit>(Channel.CONFLATED)
    private var state = SyncState()
    private var loaded = false
    private var pending: Job? = null

    private var enabledFlag by mutableStateOf(prefs.getBoolean("enabled", false))
    private var enabledLink by mutableStateOf(prefs.getString("enabled_link", null).orEmpty())
    /** Sync authorization is bound to a single paired NAS, never carried over to another one. */
    val enabled: Boolean get() = enabledFlag && enabledLink.isNotEmpty() && enabledLink == client.linkId
    var kinds by mutableStateOf(prefs.getStringSet("kinds", null)?.mapNotNullTo(linkedSetOf()) { SyncKind.of(it) }?.toSet()
        ?: SyncKind.entries.toSet())
        private set
    /** Videos sent from the web console. Only receives: nothing from this phone is uploaded for it. */
    var inbox by mutableStateOf(prefs.getBoolean("inbox", true))
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set
    var syncedAt by mutableLongStateOf(0L)
        private set
    var rejectedCount by mutableIntStateOf(0)
        private set
    /** Grows whenever something from another device was written here, so open lists can reload. */
    var revision by mutableIntStateOf(0)
        private set
    var received by mutableIntStateOf(0)
        private set

    init {
        // One-time migration for installs that turned sync on before authorization was scoped per NAS.
        if (enabledFlag && !prefs.contains("enabled_link")) {
            if (client.linkId.isNotEmpty()) {
                enabledLink = client.linkId
                prefs.edit().putString("enabled_link", enabledLink).apply()
            } else {
                enabledFlag = false
                prefs.edit().putBoolean("enabled", false).apply()
            }
        }
        scope.launch {
            for (ignored in writes) {
                try { save() } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Retried with the next change. */ }
                delay(3_000)
            }
        }
    }

    private fun serverNow(): Long = now() + state.clockOffset

    /** Clears persisted authorization when the connected NAS changes to a different pairing. */
    fun checkLink() {
        if (!enabledFlag) return
        val current = client.linkId
        if (enabledLink == current && current.isNotEmpty()) return
        val switched = enabledLink.isNotEmpty() && current.isNotEmpty()
        enabledFlag = false
        enabledLink = ""
        prefs.edit().putBoolean("enabled", false).remove("enabled_link").apply()
        pending?.cancel()
        pending = null
        state = SyncState(link = current)
        syncedAt = 0L
        rejectedCount = 0
        error = if (switched) "已更换 NAS，如需跨设备同步请重新开启" else ""
    }

    private val pushing get() = if (enabled) kinds else emptySet()
    private val pulling get() = if (inbox) pushing + SyncKind.LATER else pushing

    fun enable(value: Boolean) {
        if (value) {
            val link = client.linkId
            if (link.isEmpty()) {
                error = "请先连接 NAS 下载服务"
                return
            }
            enabledFlag = true
            enabledLink = link
            prefs.edit().putBoolean("enabled", true).putString("enabled_link", link).apply()
            rejectedCount = 0
            error = ""
            request(0)
        } else {
            enabledFlag = false
            enabledLink = ""
            prefs.edit().putBoolean("enabled", false).remove("enabled_link").apply()
            pending?.cancel()
            pending = null
            rejectedCount = 0
            error = ""
        }
    }

    fun choose(kind: SyncKind, value: Boolean) {
        kinds = if (value) kinds + kind else kinds - kind
        prefs.edit().putStringSet("kinds", kinds.map { it.code }.toSet()).apply()
        if (value && enabled) request()
    }

    fun receive(value: Boolean) {
        inbox = value
        prefs.edit().putBoolean("inbox", value).apply()
        if (value) request(0)
    }

    fun clearReceived() { received = 0 }

    /** After a backup was merged: offer everything here again. Items the NAS already knows are skipped by time. */
    fun resend() {
        checkLink()
        if (!enabled) return
        scope.launch {
            load()
            checkLink()
            if (!enabled) return@launch
            state = state.copy(pushed = emptySet())
            request(0)
        }
    }

    private suspend fun save() = disk.withLock { file.write(state) }

    private suspend fun load() {
        if (loaded) return
        // A damaged file only costs a full merge; the phone's own library is stored elsewhere.
        val saved = try { file.read() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (loaded) return
        state = (saved ?: SyncState()).let { it.copy(outbox = it.outbox + state.outbox) }
        syncedAt = state.syncedAt
        loaded = true
    }

    /** Called for every edit the user makes on this phone. */
    fun changed(kind: SyncKind, key: String, deleted: Boolean = false, data: JsonObject = JsonObject(emptyMap())) {
        checkLink()
        if (key.isBlank() || kind !in pushing || incognito() || !client.has("sync")) return
        val link = client.linkId
        scope.launch {
            load()
            checkLink()
            if (link != client.linkId || kind !in pushing || incognito() || !client.has("sync")) return@launch
            if (state.link != link) state = SyncState(link = link)
            // An edit here must win over a change that was already seen, even if that device's clock runs ahead.
            val time = maxOf(serverNow(), (state.versions["${kind.code}:$key"] ?: 0L) + 1)
            state = state.queue(listOf(SyncChange(kind.code, key, time, deleted, data)))
            writes.trySend(Unit)
            request()
        }
    }

    private fun request(wait: Long = 4_000) {
        pending?.cancel()
        pending = scope.launch {
            delay(wait)
            pending = null
            syncNow()
        }
    }

    /** Runs while the app is visible. */
    suspend fun keepFresh() {
        while (true) {
            checkLink()
            if (now() - syncedAt >= 45 && error.isEmpty() || now() - lastAttempt >= 120) syncNow()
            delay(60_000)
        }
    }

    private var lastAttempt = 0L

    suspend fun syncNow() {
        checkLink()
        if (!client.has("sync") || pulling.isEmpty() || incognito()) return
        lock.withLock {
            checkLink()
            if (!client.has("sync") || pulling.isEmpty() || incognito()) return
            lastAttempt = now()
            busy = true
            try {
                load()
                val warning = exchange()
                error = warning.orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = nasFailure(e)
            } finally {
                busy = false
            }
        }
    }

    private fun prepare(): Set<SyncKind> {
        val link = client.linkId
        if (state.link != link) state = SyncState(link = link)
        val pull = pulling.mapTo(linkedSetOf()) { it.code }
        val push = pushing.mapTo(linkedSetOf()) { it.code }
        val added = pushing.filterTo(linkedSetOf()) { it.code !in state.pushed }
        state = state.copy(
            // A newly selected kind has to see the older changes that were skipped until now.
            cursor = if (state.pulled.containsAll(pull)) state.cursor else 0L,
            pulled = pull, outbox = state.outbox.filter { it.kind in push },
        )
        return added
    }

    private suspend fun exchange(): String? {
        val link = client.linkId
        val added = prepare()
        for (kind in added) {
            if (link != client.linkId || incognito() || kind !in pushing) continue
            val existing = library.snapshot(kind, serverNow()).filter(state::accepts)
            if (link != client.linkId || incognito()) return null
            // Only mark this kind pushed once its initial snapshot has been read successfully.
            if (kind in pushing) state = state.queue(existing).copy(pushed = state.pushed + kind.code)
        }
        val nas = client.endpoint()
        var fresh = 0
        val refusals = mutableListOf<SyncRefusal>()
        for (round in 0 until MAX_ROUNDS) {
            checkLink()
            if (link != client.linkId || incognito()) return null
            val activePull = pulling.mapTo(linkedSetOf()) { it.code }
            val activePush = pushing.mapTo(linkedSetOf()) { it.code }
            if (activePull.isEmpty()) return null
            val batch = state.outbox.filter { it.kind in activePush }.take(BATCH)
            val sentBySlot = batch.associateBy { it.slot }
            val reply = client.api.sync(nas, state.cursor, batch)
            checkLink()
            if (link != client.linkId || incognito()) return null
            val clockOffset = if (reply.serverTime > 1_000_000_000L) reply.serverTime - now() else state.clockOffset
            val wanted = reply.changes
                .filter { change -> change.kind in activePull && change.key.length <= 128 &&
                    state.acceptsCorrection(change, sentBySlot, reply.serverTime) }
                .groupBy { it.slot }.map { (_, versions) -> versions.maxBy { it.updatedAt } }
            for ((code, changes) in wanted.groupBy { it.kind }) {
                val kind = SyncKind.of(code) ?: continue
                val addedCount = library.apply(kind, changes)
                if (kind == SyncKind.LATER) fresh += addedCount
            }
            if (wanted.isNotEmpty()) revision++
            if (reply.rejected.isNotEmpty()) refusals += reply.rejected
            // Remove the whole sent batch (including rejected items) so malformed records are never auto-resent.
            state = state.applied(wanted).sent(batch).copy(cursor = reply.cursor, syncedAt = now(), clockOffset = clockOffset)
            save()
            if (!reply.hasMore && state.outbox.none { it.kind in activePush }) break
        }
        syncedAt = state.syncedAt
        received += fresh
        rejectedCount = refusals.size
        if (refusals.isEmpty()) return null
        val reason = refusals.firstNotNullOfOrNull { it.error.trim().takeIf(String::isNotEmpty) }?.take(60)
        return "有 ${refusals.size} 条记录被 NAS 拒绝，未重发" + if (reason != null) "（$reason）" else ""
    }

    private companion object {
        const val BATCH = 200
        const val MAX_ROUNDS = 50
    }
}
