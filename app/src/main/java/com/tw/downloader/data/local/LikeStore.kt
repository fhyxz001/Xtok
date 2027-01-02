package com.tw.downloader.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.tw.downloader.data.model.LikeRecord
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.withCurrentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Keep likes out of Android backup, the media cache and the download/ignore history. */
internal class LikeStore(context: Context) : SQLiteOpenHelper(
    context, context.noBackupFilesDir.resolve("likes.db").absolutePath, null, 1,
) {
    private val json = Json { ignoreUnknownKeys = true }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE likes (video_key TEXT PRIMARY KEY, video TEXT NOT NULL, liked_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    suspend fun load(): List<LikeRecord> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT video, liked_at FROM likes", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    // One unreadable row must not hide every other like, or block new ones. It stays in the database.
                    val video = runCatching { json.decodeFromString<VideoEntry>(cursor.getString(0)) }.getOrNull()?.withCurrentId() ?: continue
                    add(LikeRecord(video, cursor.getLong(1)))
                }
            }
        }
    }

    suspend fun merge(records: List<LikeRecord>) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            records.forEach { record ->
                db.execSQL("INSERT OR IGNORE INTO likes(video_key, video, liked_at) VALUES(?,?,?)",
                    arrayOf<Any>(record.video.likeKey, json.encodeToString(record.video), record.likedAt))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    suspend fun save(record: LikeRecord, liked: Boolean) = withContext(Dispatchers.IO) {
        val key = record.video.likeKey
        if (liked) {
            val values = ContentValues().apply {
                put("video_key", key)
                put("video", json.encodeToString(record.video))
                put("liked_at", record.likedAt)
            }
            writableDatabase.replaceOrThrow("likes", null, values)
        } else {
            writableDatabase.delete("likes", "video_key = ?", arrayOf(key))
        }
        Unit
    }
}
