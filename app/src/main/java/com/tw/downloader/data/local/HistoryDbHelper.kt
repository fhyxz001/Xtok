package com.tw.downloader.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.tw.downloader.data.model.AuthorRecord
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.DownloadRecord
import com.tw.downloader.data.model.HistoryRecord
import com.tw.downloader.data.model.HistoryStats
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.utils.FormatUtils
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SQLite history & author follow/block database mirroring reference project app/history.py.
 * Zero external dependencies — uses Android's built-in SQLiteOpenHelper with WAL enabled.
 */
class HistoryDbHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val lock = Any()
    private val migrationLock = Any()
    @Volatile private var legacyMigrationDone = false
    private val appContext = context.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        createTables(db)
        createIndexes(db)
    }

    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_videos_status ON videos(status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_videos_url_cd ON videos(url_cd)")
    }

    private fun createTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS videos (
                id TEXT PRIMARY KEY,
                status TEXT NOT NULL,
                title TEXT DEFAULT '',
                thumbnail TEXT DEFAULT '',
                url TEXT DEFAULT '',
                tweet_url TEXT DEFAULT '',
                tweet_account TEXT DEFAULT '',
                author_url TEXT DEFAULT '',
                url_cd TEXT DEFAULT '',
                file_path TEXT DEFAULT '',
                duration INTEGER,
                pv INTEGER,
                favorite INTEGER,
                posted_at TEXT DEFAULT '',
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS authors (
                handle TEXT PRIMARY KEY,
                display_handle TEXT DEFAULT '',
                relation TEXT NOT NULL,
                note TEXT DEFAULT '',
                created_at TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // CREATE TABLE IF NOT EXISTS leaves an older table as it is, so add what it lacks. Rows are never touched.
        createTables(db)
        addMissingColumns(db, "videos", videoColumns)
        addMissingColumns(db, "authors", mapOf("display_handle" to "TEXT DEFAULT ''", "note" to "TEXT DEFAULT ''"))
        createIndexes(db)
    }

    private fun addMissingColumns(db: SQLiteDatabase, table: String, columns: Map<String, String>) {
        val existing = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) existing += cursor.getString(name)
        }
        for ((name, type) in columns) if (name !in existing) db.execSQL("ALTER TABLE $table ADD COLUMN $name $type")
    }

    /**
     * One-time seamless migration of legacy SharedPreferences `download_records`.
     */
    fun migrateLegacyRecordsIfNeeded() {
        if (legacyMigrationDone) return
        synchronized(migrationLock) {
            if (legacyMigrationDone) return
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_LEGACY_MIGRATED, false)) {
                legacyMigrationDone = true
                return
            }
            val raw = prefs.getString("download_records", null)
            if (!raw.isNullOrBlank()) {
                try {
                    val json = Json { ignoreUnknownKeys = true }
                    val legacy = json.decodeFromString<List<DownloadRecord>>(raw)
                    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    synchronized(lock) {
                        val db = writableDatabase
                        db.beginTransaction()
                        try {
                            for (rec in legacy) {
                                if (rec.id.isBlank()) continue
                                val ts = if (rec.downloadedAt > 0L) sdf.format(Date(rec.downloadedAt)) else FormatUtils.nowText()
                                val cv = ContentValues().apply {
                                    put("id", rec.id)
                                    put("status", VideoStatus.DOWNLOADED)
                                    put("title", rec.title)
                                    put("thumbnail", if (rec.thumbnail.startsWith("http")) rec.thumbnail else "")
                                    put("url", rec.url)
                                    put("file_path", rec.filePath)
                                    put("created_at", ts)
                                    put("updated_at", ts)
                                }
                                db.insertWithOnConflict("videos", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
                            }
                            db.setTransactionSuccessful()
                        } finally {
                            db.endTransaction()
                        }
                    }
                } catch (_: kotlinx.serialization.SerializationException) {
                    // Don't crash on malformed legacy JSON, and don't read it again on every start.
                } catch (_: Exception) {
                    // Full or busy storage: the old records are still there, so try again next time.
                    return
                }
            }
            prefs.edit().putBoolean(KEY_LEGACY_MIGRATED, true).apply()
            legacyMigrationDone = true
        }
    }

    fun normalizeHandle(raw: String?): String =
        raw?.trim()?.trimStart('@')?.lowercase(Locale.US).orEmpty()

    fun recordVideoStatus(
        videoId: String,
        status: String,
        title: String = "",
        thumbnail: String = "",
        url: String = "",
        tweetUrl: String = "",
        tweetAccount: String = "",
        authorUrl: String = "",
        urlCd: String = "",
        filePath: String = "",
        duration: Long? = null,
        pv: Long? = null,
        favorite: Long? = null,
        postedAt: String = "",
    ) {
        val vid = videoId.trim()
        if (vid.isEmpty() || status !in VALID_STATUSES) return
        val now = FormatUtils.nowText()
        val safeThumb = if (thumbnail.startsWith("http")) thumbnail else ""
        val cleanAccount = tweetAccount.trim().trimStart('@')
        migrateLegacyRecordsIfNeeded()

        synchronized(lock) {
            val db = writableDatabase
            val cursor = db.rawQuery("SELECT id FROM videos WHERE id = ?", arrayOf(vid))
            val exists = cursor.use { it.moveToFirst() }
            if (exists) {
                val sql = """
                    UPDATE videos
                    SET status = ?,
                        title = CASE WHEN ? != '' THEN ? ELSE title END,
                        thumbnail = CASE WHEN ? != '' THEN ? ELSE thumbnail END,
                        url = CASE WHEN ? != '' THEN ? ELSE url END,
                        tweet_url = CASE WHEN ? != '' THEN ? ELSE tweet_url END,
                        tweet_account = CASE WHEN ? != '' THEN ? ELSE tweet_account END,
                        author_url = CASE WHEN ? != '' THEN ? ELSE author_url END,
                        url_cd = CASE WHEN ? != '' THEN ? ELSE url_cd END,
                        file_path = CASE WHEN ? != '' THEN ? ELSE file_path END,
                        duration = COALESCE(?, duration),
                        pv = COALESCE(?, pv),
                        favorite = COALESCE(?, favorite),
                        posted_at = CASE WHEN ? != '' THEN ? ELSE posted_at END,
                        updated_at = ?
                    WHERE id = ?
                """.trimIndent()
                val args = arrayOf<Any?>(
                    status,
                    title, title,
                    safeThumb, safeThumb,
                    url, url,
                    tweetUrl, tweetUrl,
                    cleanAccount, cleanAccount,
                    authorUrl, authorUrl,
                    urlCd, urlCd,
                    filePath, filePath,
                    duration, pv, favorite,
                    postedAt, postedAt,
                    now, vid,
                )
                db.execSQL(sql, args)
            } else {
                val cv = ContentValues().apply {
                    put("id", vid)
                    put("status", status)
                    put("title", title)
                    put("thumbnail", safeThumb)
                    put("url", url)
                    put("tweet_url", tweetUrl)
                    put("tweet_account", cleanAccount)
                    put("author_url", authorUrl)
                    put("url_cd", urlCd)
                    put("file_path", filePath)
                    if (duration != null) put("duration", duration) else putNull("duration")
                    if (pv != null) put("pv", pv) else putNull("pv")
                    if (favorite != null) put("favorite", favorite) else putNull("favorite")
                    put("posted_at", postedAt)
                    put("created_at", now)
                    put("updated_at", now)
                }
                db.insertOrThrow("videos", null, cv)
            }
        }
    }

    fun removeVideoRecord(videoId: String): Boolean {
        val vid = videoId.trim()
        if (vid.isEmpty()) return false
        migrateLegacyRecordsIfNeeded()
        synchronized(lock) {
            return writableDatabase.delete("videos", "id = ?", arrayOf(vid)) > 0
        }
    }

    // An older feed can identify a video by url_cd. Never erase a newer download on unhide.
    fun restoreIgnored(id: String, urlCd: String) {
        migrateLegacyRecordsIfNeeded()
        synchronized(lock) {
            val count = writableDatabase.delete(
                "videos",
                "status = ? AND (id = ? OR (? <> '' AND (id = ? OR url_cd = ?)))",
                arrayOf(VideoStatus.IGNORED, id, urlCd, urlCd, urlCd),
            )
            check(count > 0) { "忽略记录已变更" }
        }
    }

    internal fun snapshot(filter: String?): HistorySnapshot {
        migrateLegacyRecordsIfNeeded()
        return synchronized(lock) {
            val statuses = mutableMapOf<String, String>()
            val aliases = mutableMapOf<String, String>()
            var downloaded = 0
            var deleted = 0
            var ignored = 0
            readableDatabase.rawQuery("SELECT id, url_cd, status FROM videos", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val status = cursor.getString(2)
                    statuses[cursor.getString(0)] = status
                    val alias = cursor.getString(1).orEmpty()
                    if (alias.isNotBlank() && aliases[alias] != VideoStatus.DOWNLOADED) aliases[alias] = status
                    when (status) {
                        VideoStatus.DOWNLOADED -> downloaded++
                        VideoStatus.DELETED -> deleted++
                        VideoStatus.IGNORED -> ignored++
                    }
                }
            }
            aliases.forEach { (key, status) -> statuses.putIfAbsent(key, status) }
            val (follows, blocks) = listAuthors()
            HistorySnapshot(
                records = listHistory(filter),
                stats = HistoryStats(downloaded, deleted, ignored, follows.size, blocks.size),
                follows = follows, blocks = blocks, statuses = statuses,
            )
        }
    }

    // Query the full index, including downloads completed since the last UI snapshot.
    internal fun downloadedPath(id: String, alias: String): String? {
        migrateLegacyRecordsIfNeeded()
        return synchronized(lock) {
            readableDatabase.rawQuery(
                """SELECT file_path FROM videos WHERE status = ? AND file_path <> '' AND
                   (id IN (?, ?) OR url_cd IN (?, ?))
                   ORDER BY (id = ?) DESC, updated_at DESC LIMIT 1""",
                arrayOf(VideoStatus.DOWNLOADED, id, alias.ifBlank { id }, id, alias.ifBlank { id }, id),
            ).use { if (it.moveToFirst()) it.getString(0) else null }
        }
    }

    fun getAllDownloadedRecordsMap(): Map<String, HistoryRecord> {
        migrateLegacyRecordsIfNeeded()
        val result = mutableMapOf<String, HistoryRecord>()
        synchronized(lock) {
            readableDatabase.rawQuery(
                "SELECT * FROM videos WHERE status = ?",
                arrayOf(VideoStatus.DOWNLOADED),
            ).use { c ->
                while (c.moveToNext()) {
                    val rec = cursorToHistory(c)
                    result[rec.id] = rec
                    if (rec.urlCd.isNotEmpty()) {
                        result[rec.urlCd] = rec
                    }
                }
            }
        }
        return result
    }

    fun listHistory(status: String? = null, limit: Int = 200): List<HistoryRecord> {
        migrateLegacyRecordsIfNeeded()
        val list = mutableListOf<HistoryRecord>()
        val hasFilter = status != null && status in VALID_STATUSES
        synchronized(lock) {
            val sql = if (hasFilter) {
                "SELECT * FROM videos WHERE status = ? ORDER BY updated_at DESC LIMIT ?"
            } else {
                "SELECT * FROM videos ORDER BY updated_at DESC LIMIT ?"
            }
            val args = if (hasFilter) arrayOf(status!!, limit.toString()) else arrayOf(limit.toString())
            readableDatabase.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    list.add(cursorToHistory(c))
                }
            }
        }
        return list
    }

    private fun cursorToHistory(c: android.database.Cursor): HistoryRecord {
        fun str(col: String): String {
            val idx = c.getColumnIndex(col)
            return if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else ""
        }
        fun longOrNull(col: String): Long? {
            val idx = c.getColumnIndex(col)
            return if (idx >= 0 && !c.isNull(idx)) c.getLong(idx) else null
        }
        return HistoryRecord(
            id = str("id"),
            status = str("status"),
            title = str("title"),
            thumbnail = str("thumbnail"),
            url = str("url"),
            tweetUrl = str("tweet_url"),
            tweetAccount = str("tweet_account"),
            authorUrl = str("author_url"),
            urlCd = str("url_cd"),
            filePath = str("file_path"),
            duration = longOrNull("duration"),
            pv = longOrNull("pv"),
            favorite = longOrNull("favorite"),
            postedAt = str("posted_at"),
            createdAt = str("created_at"),
            updatedAt = str("updated_at"),
        )
    }

    // ── Authors follow / block ──

    fun setAuthorRelation(handle: String, relation: AuthorRelation, note: String = "") {
        val norm = normalizeHandle(handle)
        if (norm.isEmpty()) return
        val display = handle.trim().trimStart('@')
        synchronized(lock) {
            val db = writableDatabase
            if (relation == AuthorRelation.NONE) {
                db.delete("authors", "handle = ?", arrayOf(norm))
                return
            }
            val cv = ContentValues().apply {
                put("handle", norm)
                put("display_handle", display)
                put("relation", relation.key)
                put("note", note.trim())
                put("created_at", FormatUtils.nowText())
            }
            check(db.replaceOrThrow("authors", null, cv) != -1L) { "作者标记写入失败" }
        }
    }

    fun listAuthors(): Pair<List<AuthorRecord>, List<AuthorRecord>> {
        val follows = mutableListOf<AuthorRecord>()
        val blocks = mutableListOf<AuthorRecord>()
        synchronized(lock) {
            readableDatabase.rawQuery(
                "SELECT handle, display_handle, relation, note, created_at FROM authors ORDER BY created_at DESC",
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    val rec = AuthorRecord(
                        handle = c.getString(0),
                        displayHandle = c.getString(1).orEmpty().ifEmpty { c.getString(0) },
                        relation = c.getString(2),
                        note = c.getString(3).orEmpty(),
                        createdAt = c.getString(4).orEmpty(),
                    )
                    when (rec.relation) {
                        AuthorRelation.FOLLOW.key -> follows.add(rec)
                        AuthorRelation.BLOCK.key -> blocks.add(rec)
                    }
                }
            }
        }
        return follows to blocks
    }

    fun getAuthorSets(): Pair<Set<String>, Set<String>> {
        val (follows, blocks) = listAuthors()
        return follows.map { it.handle }.toSet() to blocks.map { it.handle }.toSet()
    }

    companion object {
        private const val DB_NAME = "history.db"
        private const val DB_VERSION = 3
        private const val PREFS_NAME = "tw_downloader"
        private const val KEY_LEGACY_MIGRATED = "legacy_records_migrated_v1"
        private val videoColumns = mapOf(
            "title" to "TEXT DEFAULT ''", "thumbnail" to "TEXT DEFAULT ''", "url" to "TEXT DEFAULT ''",
            "tweet_url" to "TEXT DEFAULT ''", "tweet_account" to "TEXT DEFAULT ''", "author_url" to "TEXT DEFAULT ''",
            "url_cd" to "TEXT DEFAULT ''", "file_path" to "TEXT DEFAULT ''", "duration" to "INTEGER", "pv" to "INTEGER",
            "favorite" to "INTEGER", "posted_at" to "TEXT DEFAULT ''",
        )
        private val VALID_STATUSES = setOf(
            VideoStatus.DOWNLOADED,
            VideoStatus.DELETED,
            VideoStatus.IGNORED,
        )
    }
}
