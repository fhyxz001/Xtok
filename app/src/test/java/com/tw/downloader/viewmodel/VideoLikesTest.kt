package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.LikeRecord
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.sourceKey
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoLikesTest {
    private val online = MediaItem("123", "https://media.invalid/video", title = "标题", urlCd = "abc", favorite = 7).toVideoEntry()

    @Test fun doubleTapIsIdempotentAndUnlikeSurvivesReopening() = runTest {
        val rows = mutableMapOf<String, Pair<String, Long>>()
        var writes = 0
        fun reopen() = VideoLikes(this, load = {
            delay(20)
            rows.values.map { (json, time) -> LikeRecord(Json.decodeFromString<VideoEntry>(json), time) }
        }, save = { record, liked ->
            writes++
            delay(10)
            val key = record.video.likeKey
            if (liked) rows[key] = Json.encodeToString(record.video) to record.likedAt else rows.remove(key)
        }, onFailure = { fail(it) })

        val likes = reopen()
        repeat(3) { likes.setLiked(online, true) }
        advanceUntilIdle()
        assertEquals(1, writes)
        assertEquals(1, likes.count)
        assertEquals("8", FormatUtils.likeLabel(online.favorite, likes.isLiked(online)))

        val restored = reopen()
        advanceUntilIdle()
        assertEquals(likes.records, restored.records)
        assertEquals(online, restored.records.single().video)
        restored.toggle(online.copy(src = "https://media.invalid/refreshed"))
        advanceUntilIdle()
        assertEquals(2, writes)
        val empty = reopen()
        advanceUntilIdle()
        assertFalse(empty.isLiked(online))
        assertEquals("7", FormatUtils.likeLabel(online.favorite, false))
    }

    @Test fun togglesDuringRestoreAndSlowSavesApplyInTapOrder() = runTest {
        val changes = mutableListOf<Boolean>()
        val likes = VideoLikes(this, load = { delay(50); listOf(LikeRecord(online, 1)) },
            save = { _, liked -> delay(if (liked) 5 else 40); changes += liked }, onFailure = { fail(it) })
        likes.toggle(online)
        likes.toggle(online)
        likes.toggle(online)
        advanceUntilIdle()
        assertEquals(listOf(false, true, false), changes)
        assertTrue(likes.records.isEmpty())
    }

    @Test fun failedWriteLeavesPreviousStateAndNextTapCanRetry() = runTest {
        val errors = mutableListOf<String>()
        var fail = true
        val likes = VideoLikes(this, load = { emptyList() },
            save = { _, _ -> if (fail) error("disk full") }, onFailure = { errors += it })
        likes.toggle(online)
        advanceUntilIdle()
        assertFalse(likes.isLiked(online))
        fail = false
        likes.toggle(online)
        advanceUntilIdle()
        assertTrue(likes.isLiked(online))
        fail = true
        likes.setLiked(online, false)
        advanceUntilIdle()
        assertTrue(likes.isLiked(online))
        assertEquals(2, errors.size)
    }

    @Test fun downloadedCopySharesLikesButUnrelatedFilesDoNot() = runTest {
        val file = LocalMediaItem("123", "content://video/1", "123.mp4", "123", 10, 20)
        val downloaded = file.copy(urlCd = "abc", hasDownloadRecord = true).toVideoEntry()
        val likes = VideoLikes(this, { listOf(LikeRecord(online, 42)) }, { _, _ -> }, { fail(it) })
        advanceUntilIdle()
        assertTrue(likes.isLiked(downloaded))
        assertTrue(likes.isLiked(online.copy(id = "abc", urlCd = "")))
        assertFalse(likes.isLiked(file.toVideoEntry()))
        assertNotEquals(file.toVideoEntry().likeKey, file.copy(uri = "content://video/2").toVideoEntry().likeKey)
        likes.toggle(downloaded)
        advanceUntilIdle()
        assertFalse(likes.isLiked(online))
    }

    @Test fun newestFirstWithFixedPlaybackOrderAndIsolatedNasConnections() = runTest {
        val conn = NasConnection("id", "name", NasProtocol.SMB, "server", 445, username = "user")
        val other = conn.copy(host = "other")
        assertEquals(conn.sourceKey(), conn.copy(name = "changed", password = "new").sourceKey())
        assertNotEquals(conn.sourceKey(), other.sourceKey())
        val nas = VideoEntry("nas:1", "smb://id/first.mp4", isNas = true, nasSourceKey = conn.sourceKey())
        val second = nas.copy(id = "nas:2", src = "smb://id/second.mp4")
        val third = nas.copy(id = "nas:3", nasSourceKey = other.sourceKey())
        val rows = listOf(nas, online, second, third).mapIndexed { index, video -> LikeRecord(video, index.toLong()) }
        val likes = VideoLikes(this, { rows }, { _, _ -> }, { fail(it) })
        advanceUntilIdle()
        assertEquals(rows.reversed(), likes.records)
        assertEquals(listOf(online), likes.playlistFor(online))
        val playlist = likes.playlistFor(nas)
        likes.toggle(second)
        advanceUntilIdle()
        assertEquals(listOf(second, nas), playlist)
        assertEquals(listOf(nas), likes.playlistFor(nas))
    }
}
