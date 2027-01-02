package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.VideoEntry
import org.junit.Assert.*
import org.junit.Test

class PlaybackHistoryTest {
    private val clip = VideoEntry(id = "v1", src = "online")

    @Test fun replayShortAndAlmostFinishedClipsButResumeLongVideos() {
        fun resume(position: Long, duration: Long) = PlaybackHistory.Record(clip, position, duration).resumeMs
        assertEquals(0L, resume(15_000L, 20_000L))
        assertEquals(0L, resume(4_999L, 40_000L))
        assertEquals(5_000L, resume(5_000L, 30_000L))
        assertEquals(0L, resume(56_000L, 60_000L))
        assertEquals(0L, resume(960_000L, 1_000_000L))
        assertEquals(0L, resume(60_000L, -1L))
        assertEquals(1f, PlaybackHistory.Record(clip, 40L, 35L).progress, 0f)
    }

    @Test fun localDownloadAndOnlineEntryShareProgressAndMostRecentSourceWins() {
        val history = PlaybackHistory()
        history.rememberPosition(clip, 15_000L, 100_000L)
        val download = clip.copy(src = "content://download", isLocal = true, hasDownloadRecord = true)
        assertEquals(15_000L, history.find(download)?.resumeMs)
        history.rememberPosition(download, 30_000L, 100_000L)
        assertEquals(download, history.records.single().video)
        assertEquals(30_000L, history.find(clip)?.resumeMs)
        assertNull(history.find(download.copy(hasDownloadRecord = false)))
    }

    @Test fun ignoresAccidentalSwipesAndBoundsSessionHistory() {
        val history = PlaybackHistory()
        history.rememberPosition(clip, 999L, 60_000L)
        assertTrue(history.records.isEmpty())
        repeat(55) { history.rememberPosition(clip.copy(id = it.toString()), 10_000L, 60_000L) }
        assertEquals(50, history.records.size)
        assertEquals("54", history.records.first().video.id)
        assertEquals("5", history.records.last().video.id)
        history.clear()
        assertTrue(history.records.isEmpty())
    }

    @Test fun deletingLocalFileDoesNotEraseAnUnrelatedOnlineVideo() {
        val local = clip.copy(src = "content://video", isLocal = true)
        val history = PlaybackHistory()
        history.rememberPosition(local, 5_000, 60_000)
        history.rememberPosition(clip, 12_000, 60_000)
        history.removeDeletedFiles(setOf(local.src))
        assertNull(history.find(local))
        assertEquals(clip, history.records.single().video)
    }

    @Test fun recentPlaylistIsRestrictedToTheSelectedServerAndSource() {
        val nas = clip.copy(id = "nas:1", isNas = true, nasSourceKey = "server-a")
        val sibling = nas.copy(id = "nas:2")
        val library = listOf(clip, nas, clip.copy(isLocal = true), nas.copy(nasSourceKey = "server-b"), sibling)
        assertEquals(listOf(nas, sibling), library.sameSourceAs(nas))
        assertEquals(listOf(clip), library.sameSourceAs(clip))
    }

    @Test fun syncedProgressTracksAliasesCapsSeenAndClearsOnRemove() {
        val key = "0123456789abcdef01234567"
        val history = PlaybackHistory()
        repeat(5005) { i ->
            history.applySynced(
                PlaybackHistory.Record(clip.copy(id = "v$i", urlCd = "cd$i"), 10_000L, 60_000L),
                time = 10_000L + i,
                finished = true,
            )
        }
        assertTrue(history.hiddenIds(com.tw.downloader.data.model.SeenFilter.WATCHED, com.tw.downloader.data.model.SeenPeriod.ALWAYS).size <= 5000)
        val nasEntry = VideoEntry(id = "xtok-nas:$key", src = "http://nas.invalid/api/xtok/library/$key", urlCd = "file_$key", provider = "xtok-nas")
        history.applySynced(PlaybackHistory.Record(nasEntry, 20_000L, 60_000L), time = 999_999L, finished = true)
        assertEquals(999_999L, history.watchedAt(nasEntry))
        assertTrue("file_$key" in history.hiddenIds(com.tw.downloader.data.model.SeenFilter.FINISHED, com.tw.downloader.data.model.SeenPeriod.ALWAYS))
        history.removeSynced("file_$key")
        assertNull(history.find(nasEntry))
        assertEquals(0L, history.watchedAt(nasEntry))
        assertFalse("file_$key" in history.hiddenIds(com.tw.downloader.data.model.SeenFilter.FINISHED, com.tw.downloader.data.model.SeenPeriod.ALWAYS))
    }

    @Test fun restoreMigratesLegacyInvalidIdsWhileKeepingLikeKey() {
        val legacy = VideoEntry(id = "海边 clip", src = "https://www.pektino.com/files/a.mp4")
        val history = PlaybackHistory()
        history.restore(PlaybackHistory.Snapshot(records = listOf(PlaybackHistory.Record(legacy, 5_000L, 60_000L))))
        val restored = history.records.single().video
        assertEquals(legacy.likeKey, restored.likeKey)
        assertTrue(com.tw.downloader.data.model.videoIdPattern.matches(restored.id))
        assertEquals("海边 clip", restored.urlCd)
    }
}
