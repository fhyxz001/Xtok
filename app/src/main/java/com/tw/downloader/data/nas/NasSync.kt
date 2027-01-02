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
) {
    /** Strictly newer wins, so an echo of our own change does nothing. */
    fun accepts(change: SyncChange) = change.updatedAt > (versions[change.slot] ?: 0L)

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

    var enabled by mutableStateOf(prefs.getBoolean("enabled", false))
        private set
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
    /** Grows whenever something from another device was written here, so open lists can reload. */
    var revision by mutableIntStateOf(0)
        private set
    var received by mutableIntStateOf(0)
        private set

    init {
        scope.launch {
            for (ignored in writes) {
                try { save() } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Retried with the next change. */ }
                delay(3_000)
            }
        }
    }

    private val pushing get() = if (enabled) kinds else emptySet()
    private val pulling get() = if (inbox) pushing + SyncKind.LATER else pushing

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("enabled", value).apply()
        error = ""
        if (value) request(0)
    }

    fun choose(kind: SyncKind, value: Boolean) {
        kinds = if (value) kinds + kind else kinds - kind
        prefs.edit().putStringSet("kinds", kinds.map { it.code }.toSet()).apply()
        if (value) request()
    }

    fun receive(value: Boolean) {
        inbox = value
        prefs.edit().putBoolean("inbox", value).apply()
        if (value) request(0)
    }

    fun clearReceived() { received = 0 }

    /** After a backup was merged: offer everything here again. Items the NAS already knows are skipped by time. */
    fun resend() {
        if (!enabled) return
        scope.launch {
            load()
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
        if (key.isBlank() || kind !in pushing || incognito() || !client.has("sync")) return
        scope.launch {
            load()
            // An edit here must win over a change that was already seen, even if that device's clock runs ahead.
            val time = maxOf(now(), (state.versions["${kind.code}:$key"] ?: 0L) + 1)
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
            if (now() - syncedAt >= 45 && error.isEmpty() || now() - lastAttempt >= 120) syncNow()
            delay(60_000)
        }
    }

    private var lastAttempt = 0L

    suspend fun syncNow() {
        if (!client.has("sync") || pulling.isEmpty() || incognito()) return
        lock.withLock {
            lastAttempt = now()
            busy = true
            try {
                load()
                exchange()
                error = ""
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
            pulled = pull, pushed = push, outbox = state.outbox.filter { it.kind in push },
        )
        return added
    }

    private suspend fun exchange() {
        val link = client.linkId
        for (kind in prepare()) {
            val existing = library.snapshot(kind, now()).filter(state::accepts)
            state = state.queue(existing)
        }
        val nas = client.endpoint()
        var fresh = 0
        for (round in 0 until MAX_ROUNDS) {
            val batch = state.outbox.take(BATCH)
            val reply = client.api.sync(nas, state.cursor, batch)
            if (link != client.linkId || incognito()) return
            val wanted = reply.changes.filter { change -> change.kind in state.pulled && change.key.length <= 128 && state.accepts(change) }
                .groupBy { it.slot }.map { (_, versions) -> versions.maxBy { it.updatedAt } }
            for ((code, changes) in wanted.groupBy { it.kind }) {
                val kind = SyncKind.of(code) ?: continue
                val added = library.apply(kind, changes)
                if (kind == SyncKind.LATER) fresh += added
            }
            if (wanted.isNotEmpty()) revision++
            state = state.applied(wanted).sent(batch).copy(cursor = reply.cursor, syncedAt = now())
            save()
            if (!reply.hasMore && state.outbox.isEmpty()) break
        }
        syncedAt = state.syncedAt
        received += fresh
    }

    private companion object {
        const val BATCH = 200
        const val MAX_ROUNDS = 50
    }
}
