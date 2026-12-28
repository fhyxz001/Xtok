package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class WatchHistoryTest {
    private val clip = VideoEntry("v1", "https://example.invalid/v1", urlCd = "old")

    @Test fun aSeekOrResumeIsNotTimeWatchedAndBufferingDoesNotCount() {
        var time = 0L
        val clock = WatchClock { time }
        val history = PlaybackHistory()
        clock.playing(true)
        time += 999
        clock.playing(false)
        time += 30_000
        clock.playing(false)
        clock.playing(true)
        time += 1_000
        history.rememberPosition(clip, 99_000, 100_000, clock.elapsedMs)
        assertTrue(history.records.isEmpty())
        assertTrue(history.hiddenIds(SeenFilter.WATCHED, SeenPeriod.ALWAYS).isEmpty())
        time++
        clock.playing(false)
        history.rememberPosition(clip, 12_000, 100_000, clock.elapsedMs)
        assertEquals(12_000L, history.find(clip)?.resumeMs)
        assertEquals(setOf("v1", "old"), history.hiddenIds(SeenFilter.WATCHED, SeenPeriod.SESSION))
        assertTrue(history.hiddenIds(SeenFilter.FINISHED, SeenPeriod.ALWAYS).isEmpty())
    }

    @Test fun persistenceRoundTripHonorsTimeWindowsCompletionAndAliases() {
        var time = 100_000_000L
        var data = ""
        val history = PlaybackHistory({ time }) { data = Json.encodeToString(it) }
        history.rememberPosition(clip, 90_000, 100_000)
        time += 86_400_001L
        val restored = PlaybackHistory(now = { time })
        restored.restore(Json.decodeFromString(data))
        assertEquals(clip, restored.records.single().video)
        assertTrue(restored.hiddenIds(SeenFilter.WATCHED, SeenPeriod.SESSION).isEmpty())
        assertTrue(restored.hiddenIds(SeenFilter.WATCHED, SeenPeriod.DAY).isEmpty())
        val hidden = restored.hiddenIds(SeenFilter.FINISHED, SeenPeriod.WEEK)
        val items = listOf(MediaItem("v1", "u"), MediaItem("v2", "n", urlCd = "old"), MediaItem("v3", "x"))
        assertEquals(listOf(items.last()), FeedFilters().applyTo(items, "", hidden))
        assertEquals(items, FeedFilters(seenFilter = SeenFilter.ALL).applyTo(items, "", hidden))
        restored.rememberPosition(clip, 5_000, 100_000)
        assertEquals(hidden, restored.hiddenIds(SeenFilter.FINISHED, SeenPeriod.WEEK))
        assertTrue(restored.hiddenIds(SeenFilter.FINISHED, SeenPeriod.DAY).isEmpty())
    }

    @Test fun incognitoNeverWritesOrResumesAndClearDefeatsLateRestore() {
        val writes = mutableListOf<PlaybackHistory.Snapshot>()
        val history = PlaybackHistory(save = { writes.add(it) })
        history.rememberPosition(clip, 12_000, 100_000)
        history.incognito = true
        history.rememberPosition(clip, 95_000, 100_000)
        history.rememberPosition(clip.copy(id = "other", urlCd = ""), 20_000, 100_000)
        assertNull(history.find(clip))
        assertEquals(1, writes.size)
        history.incognito = false
        assertEquals(12_000L, history.find(clip)?.positionMs)
        assertTrue(history.hiddenIds(SeenFilter.FINISHED, SeenPeriod.ALWAYS).isEmpty())
        history.clear()
        history.restore(writes.first())
        assertTrue(history.records.isEmpty())
        assertTrue(history.hiddenIds(SeenFilter.WATCHED, SeenPeriod.ALWAYS).isEmpty())
        assertEquals(PlaybackHistory.Snapshot(), writes.last())
    }

    @Test fun sessionOnlyErasesStorageAndDoesNotPersistFurtherEvents() {
        val writes = mutableListOf<PlaybackHistory.Snapshot>()
        val history = PlaybackHistory(save = { writes.add(it) })
        history.setPersistence(false)
        history.rememberPosition(clip, 30_000, 100_000)
        assertEquals(PlaybackHistory.Snapshot(), writes.single())
        assertNotNull(history.find(clip))
        history.setPersistence(true)
        assertEquals(history.records, writes.last().records)
    }

    @Test fun seenIndexOutlivesRecentsWithoutMixingLocalOrNasNames() {
        val history = PlaybackHistory()
        repeat(55) { history.rememberPosition(clip.copy(id = "v$it", urlCd = ""), 4_000, 60_000) }
        history.rememberPosition(clip.copy(id = "local", isLocal = true), 5_000, 100_000)
        history.rememberPosition(clip.copy(id = "server", isNas = true), 5_000, 100_000)
        assertEquals(50, history.records.size)
        val hidden = history.hiddenIds(SeenFilter.WATCHED, SeenPeriod.ALWAYS)
        assertEquals(55, hidden.size)
        assertTrue("v0" in hidden)
        assertFalse("old" in hidden)
    }
}
