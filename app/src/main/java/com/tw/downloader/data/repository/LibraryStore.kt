package com.tw.downloader.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.*
import com.tw.downloader.data.local.SnapshotFile
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.model.withCurrentId
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal const val FAVORITES = "favorites"
internal const val LATER = "later"

@Serializable
internal data class Album(
    val id: String,
    val name: String,
    val videos: List<VideoEntry> = emptyList(),
    val coverKey: String = "",
) {
    val builtIn get() = id == FAVORITES || id == LATER
    val cover get() = videos.find { it.likeKey == coverKey } ?: videos.firstOrNull()
    operator fun contains(video: VideoEntry) = videos.any { it.likeKey == video.likeKey }
    fun add(items: List<VideoEntry>) = copy(videos = (videos + items).distinctBy { it.likeKey })
    fun remove(keys: Set<String>) = copy(videos = videos.filterNot { it.likeKey in keys },
        coverKey = coverKey.takeUnless { it in keys }.orEmpty())
    fun move(key: String, to: Int): Album {
        val from = videos.indexOfFirst { it.likeKey == key }
        if (from < 0 || to !in videos.indices || from == to) return this
        return copy(videos = videos.toMutableList().apply { add(to, removeAt(from)) })
    }
}

@Serializable
internal data class TimeMark(val positionMs: Long, val note: String)

@Serializable
internal data class Library(
    val albums: List<Album> = listOf(Album(FAVORITES, "默认收藏夹"), Album(LATER, "稍后再看")),
    val recent: List<String> = emptyList(),
    val unavailable: Set<String> = emptySet(),
    val marks: Map<String, List<TimeMark>> = emptyMap(),
) {
    fun mark(key: String, point: TimeMark, remove: Boolean = false): Library {
        require(point.positionMs >= 0 && point.note.length <= 60)
        val rest = marks[key].orEmpty().filterNot { it.positionMs == point.positionMs }
        val next = if (remove) rest else (rest + point).sortedBy { it.positionMs }
        return copy(marks = if (next.isEmpty()) marks - key else marks + (key to next))
    }

    operator fun get(id: String) = albums.firstOrNull { it.id == id }
    fun edit(id: String, change: (Album) -> Album) = copy(albums = albums.map { if (it.id == id) change(it) else it })
    fun name(id: String?, raw: String, video: VideoEntry? = null): Library {
        val name = raw.trim()
        require(name.isNotBlank() && name.length <= 40) { "名称需为 1 至 40 个字符" }
        require(albums.none { it.id != id && it.name.equals(name, ignoreCase = true) }) { "已存在同名合集" }
        return if (id == null) copy(albums = albums + Album(UUID.randomUUID().toString(), name, listOfNotNull(video)))
        else edit(id) { if (it.builtIn) it else it.copy(name = name) }
    }
    fun delete(id: String) = copy(albums = albums.filter { it.builtIn || it.id != id })
    fun transfer(from: String, keys: Set<String>, to: String?): Library {
        val source = get(from) ?: return this
        if (from == to || (to != null && get(to) == null)) return this
        val next = edit(from) { it.remove(keys) }
        return if (to == null) next else next.edit(to) { it.add(source.videos.filter { v -> v.likeKey in keys }) }
    }
    fun availability(key: String, missing: Boolean): Library {
        if (missing == (key in unavailable)) return this
        if (missing && albums.none { album -> album.videos.any { it.likeKey == key } }) return this
        return copy(unavailable = if (missing) unavailable + key else unavailable - key)
    }
    fun rememberSearch(raw: String, incognito: Boolean): Library {
        val query = raw.trim().take(120)
        if (query.isEmpty() || incognito) return this
        return copy(recent = (listOf(query) + recent.filterNot { it.equals(query, ignoreCase = true) }).take(12))
    }
}

/** One writer for all screens, including edits made while the initial snapshot is loading. */
internal class LibraryStore(
    context: Context,
    private val onLater: (VideoEntry, Boolean) -> Unit = { _, _ -> },
    private val feedback: (VideoEntry, Boolean) -> Unit = { _, _ -> },
) {
    private val file = SnapshotFile(context.noBackupFilesDir.resolve("library.json"), Library.serializer())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    var state by mutableStateOf(Library())
        private set
    var loaded by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    init { update { it } }

    private suspend fun load() {
        if (loaded) return
        val raw = file.read() ?: Library()
        state = raw.copy(albums = raw.albums.map { album -> album.copy(videos = album.videos.map { it.withCurrentId() }) })
        loaded = true
    }

    /** The saved library, even when it is asked for right after the app started. */
    suspend fun current(): Library = lock.withLock { load(); state }

    fun update(note: Boolean = true, change: (Library) -> Library) {
        scope.launch {
            lock.withLock {
                try {
                    load()
                    val changeSet = change(state)
                    val next = if (changeSet.unavailable.isEmpty() || changeSet.albums == state.albums) changeSet else {
                        val saved = changeSet.albums.flatMap { it.videos }.mapTo(hashSetOf()) { it.likeKey }
                        changeSet.copy(unavailable = changeSet.unavailable.intersect(saved))
                    }
                    if (next != state) {
                        file.write(next)
                        val previous = state
                        state = next
                        reportLater(previous, next)
                        if (note && previous.albums != next.albums) {
                            val before = previous.albums.flatMap { it.videos }.associateBy { it.likeKey }
                            val after = next.albums.flatMap { it.videos }.associateBy { it.likeKey }
                            (after.keys - before.keys).forEach { feedback(after.getValue(it), true) }
                            (before.keys - after.keys).forEach { feedback(before.getValue(it), false) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalArgumentException) {
                    error = if (loaded) e.message ?: "操作失败" else "收藏数据无法读取"
                } catch (_: Exception) {
                    error = "收藏和搜索记录读写失败，请检查设备存储"
                }
            }
        }
    }
    private fun reportLater(previous: Library, next: Library) {
        val before = previous[LATER]?.videos.orEmpty().associateBy { it.likeKey }
        val after = next[LATER]?.videos.orEmpty().associateBy { it.likeKey }
        (after.keys - before.keys).forEach { onLater(after.getValue(it), true) }
        (before.keys - after.keys).forEach { onLater(before.getValue(it), false) }
    }

    suspend fun merge(imported: Library) = lock.withLock {
        check(loaded)
        val previous = state
        val next = state.mergeBackup(imported)
        file.write(next)
        state = next
        reportLater(previous, next)
    }

    /** Changes from another device: no learning signal, and nothing is sent back. */
    suspend fun applySynced(change: (Library) -> Library) = lock.withLock {
        load()
        val next = change(state)
        if (next != state) {
            file.write(next)
            state = next
        }
    }

    fun toggle(id: String, video: VideoEntry) = update { library ->
        library.edit(id) { if (video in it) it.remove(setOf(video.likeKey)) else it.add(listOf(video)) }
    }
}

/** Only public feed metadata is indexed. No NAS sessions, credentials, or search queries in this database. */
internal class FeedIndex(context: Context) : SQLiteOpenHelper(
    context, context.noBackupFilesDir.resolve("catalog.db").absolutePath, null, 1,
) {
    private val json = Json { ignoreUnknownKeys = true }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE catalog (media_key TEXT PRIMARY KEY, video TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    suspend fun index(items: List<MediaItem>) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (item in items) {
                ensureActive()
                val video = item.toVideoEntry()
                db.replaceOrThrow("catalog", null, ContentValues().apply {
                    put("media_key", video.likeKey)
                    put("video", json.encodeToString(video))
                })
            }
            db.execSQL("DELETE FROM catalog WHERE rowid IN (SELECT rowid FROM catalog ORDER BY rowid DESC LIMIT -1 OFFSET 5000)")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    suspend fun clear() = withContext(Dispatchers.IO) { writableDatabase.delete("catalog", null, null) }

    suspend fun read() = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT video FROM catalog ORDER BY rowid DESC", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    ensureActive()
                    runCatching { json.decodeFromString<VideoEntry>(cursor.getString(0)) }.getOrNull()?.withCurrentId()?.let(::add)
                }
            }
        }
    }
}
