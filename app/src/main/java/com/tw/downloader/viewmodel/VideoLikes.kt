package com.tw.downloader.viewmodel

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import com.tw.downloader.data.model.LikeRecord
import com.tw.downloader.data.model.VideoEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class VideoLikes(
    private val scope: CoroutineScope,
    private val load: suspend () -> List<LikeRecord>,
    private val save: suspend (LikeRecord, Boolean) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val mutex = Mutex()
    private var loaded = false
    private val byKey = mutableStateMapOf<String, LikeRecord>()
    val records by derivedStateOf { byKey.values.sortedByDescending { it.likedAt } }
    val count get() = byKey.size

    init { refresh() }

    fun isLiked(video: VideoEntry) = video.likeKey in byKey

    // Keep a fixed order while playing, and never mix NAS credentials or media sources.
    fun playlistFor(video: VideoEntry): List<VideoEntry> = records.map { it.video }.sameSourceAs(video)

    fun refresh() = serialized { restore() }

    private suspend fun restore() {
        val saved = load()
        byKey.clear()
        byKey.putAll(saved.associateBy { it.video.likeKey })
        loaded = true
    }

    // Double taps always like. Button taps toggle the last committed state, even during a write.
    fun toggle(video: VideoEntry) = update(video, null)
    fun setLiked(video: VideoEntry, liked: Boolean) = update(video, liked)

    fun restoreLike(record: LikeRecord) = serialized {
        if (!loaded) restore()
        if (isLiked(record.video)) return@serialized
        save(record, true)
        byKey[record.video.likeKey] = record
    }

    private fun update(video: VideoEntry, desired: Boolean?) = serialized {
        if (!loaded) restore()
        val current = byKey[video.likeKey]
        val liked = desired ?: (current == null)
        if (liked == (current != null)) return@serialized
        val record = current ?: LikeRecord(video, System.currentTimeMillis())
        save(record, liked)
        if (liked) byKey[video.likeKey] = record else byKey.remove(video.likeKey)
    }

    private fun serialized(action: suspend () -> Unit) {
        scope.launch {
            try {
                mutex.withLock { action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onFailure("点赞记录更新失败：${error.message}")
            }
        }
    }
}
