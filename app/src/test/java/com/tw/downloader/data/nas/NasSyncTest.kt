package com.tw.downloader.data.nas

import com.tw.downloader.data.model.NasVideo
import com.tw.downloader.data.model.TWI_IDOL
import com.tw.downloader.data.model.SeenFilter
import com.tw.downloader.data.model.SeenPeriod
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.nasVideo
import com.tw.downloader.data.repository.ClipBoard
import com.tw.downloader.data.repository.ClipSort
import com.tw.downloader.data.repository.IdolBoard
import com.tw.downloader.data.repository.nasRange
import com.tw.downloader.data.repository.nasSort
import com.tw.downloader.data.repository.progressData
import com.tw.downloader.data.repository.toMediaItem
import com.tw.downloader.viewmodel.PlaybackHistory
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class NasSyncTest {
    private val id = "1900000000000000001"
    private val entry = VideoEntry(id, "https://video.twimg.com/a.mp4", title = "clip", provider = TWI_IDOL)
    private fun like(time: Long, deleted: Boolean = false) = SyncChange("like", id, time, deleted)

    @Test fun onlyAStrictlyNewerChangeIsAccepted() {
        val state = SyncState().applied(listOf(like(10)))
        assertFalse(state.accepts(like(9)))
        assertFalse(state.accepts(like(10)))
        assertTrue(state.accepts(like(11)))
        assertTrue(state.accepts(SyncChange("later", id, 1)))
    }

    @Test fun theOutboxKeepsOnlyTheLatestStateOfAnItem() {
        val first = like(10)
        val last = like(12, deleted = true)
        val state = SyncState().queue(listOf(first)).queue(listOf(SyncChange("later", id, 11))).queue(listOf(last))
        assertEquals(listOf("later", "like"), state.outbox.map { it.kind })
        assertEquals(last, state.outbox.last())
        assertEquals(12L, state.versions["like:$id"])
    }

    @Test fun anEditMadeDuringARequestIsNotLost() {
        val sent = like(10)
        val state = SyncState().queue(listOf(sent))
        val edited = state.queue(listOf(like(11, deleted = true)))
        assertEquals(listOf(like(11, deleted = true)), edited.sent(listOf(sent)).outbox)
        assertTrue(state.sent(listOf(sent)).outbox.isEmpty())
    }

    @Test fun progressSurvivesAFileAndArrivesAsTheSameRecord() {
        val record = PlaybackHistory.Record(entry, 30_000, 60_000)
        val change = SyncChange("progress", id, 5, data = checkNotNull(progressData(record)))
        val state = Json.decodeFromString<SyncState>(Json.encodeToString(SyncState().queue(listOf(change))))
        val received = state.outbox.single()
        assertEquals(entry, received.video()?.toEntry())
        assertEquals(30_000L, received.long("position_ms"))
        assertEquals(60_000L, received.long("duration_ms"))
        assertFalse(received.flag("finished"))
        // Nothing in a snapshot says who sent it.
        assertFalse(received.data.containsKey("request_id"))
        assertNull(progressData(record.copy(video = entry.copy(isLocal = true))))
    }

    @Test fun aSnapshotForAnotherVideoIsIgnored() {
        val data = videoData(checkNotNull(entry.nasVideo()))
        assertNull(SyncChange("like", "other", 1, data = data).video())
        assertNull(SyncChange("like", id, 1, data = JsonObject(mapOf("video_id" to JsonPrimitive(id)))).video())
    }

    @Test fun progressFromAnotherDeviceTakesItsPlaceInTheRecentList() {
        var time = 1_000_000L
        val history = PlaybackHistory({ time })
        fun video(name: String) = entry.copy(id = name, src = "https://video.twimg.com/$name.mp4")
        history.rememberPosition(video("old"), 5_000, 60_000)
        time += 100_000
        history.rememberPosition(video("new"), 5_000, 60_000)
        history.applySynced(PlaybackHistory.Record(video("between"), 54_000, 60_000), 1_050_000, finished = true)
        assertEquals(listOf("new", "between", "old"), history.records.map { it.video.id })
        assertEquals(setOf("between"), history.hiddenIds(SeenFilter.FINISHED, SeenPeriod.ALWAYS))
        history.removeSynced("old")
        assertEquals(listOf("new", "between"), history.records.map { it.video.id })
        history.incognito = true
        history.applySynced(PlaybackHistory.Record(video("secret"), 1, 60_000), 9_000_000, finished = false)
        history.incognito = false
        assertEquals(listOf("new", "between"), history.records.map { it.video.id })
    }

    // ── Feeds loaded by the NAS ──

    @Test fun boardNamesMatchTheSharedTable() {
        assertEquals(listOf("daily", "weekly", "monthly", "yearly", "weekly_likes", "monthly_likes", "yearly_likes", "newest", "random"),
            IdolBoard.entries.map { it.nasRange })
        assertEquals(listOf("trending", "daily", "weekly", "monthly", "newest", "all"), ClipBoard.entries.map { it.nasRange })
        assertEquals("trending", ClipBoard.HEAT.nasRange)
        assertEquals(setOf("default", "favorite", "pv", "duration_desc", "newest"), ClipSort.entries.map { it.nasSort }.toSet())
    }

    @Test fun feedItemsGetTheSameIdentityAsADirectListing() {
        val video = NasFeedVideo(id = id, source = TWI_IDOL, url = "https://video.twimg.com/a.mp4", author = "@Alice",
            sourceUrl = "https://x.com/i/web/status/$id", duration = 0)
        val item = checkNotNull(video.toMediaItem())
        assertEquals("Alice", item.tweetAccount)
        assertEquals("@Alice", item.title)
        assertNull(item.duration)
        assertEquals(TWI_IDOL, item.provider)
        assertNull(video.copy(url = "https://evil.example/a.mp4").toMediaItem())
        assertNull(video.copy(source = "sourcez").toMediaItem())
    }

    @Test fun acceptsSameSecondConflictCorrectionAndClampedClock() {
        val sent = like(1_700_000_000L, deleted = false)
        val state = SyncState().queue(listOf(sent))
        // Identical echo at the same timestamp is ignored.
        assertFalse(state.acceptsCorrection(sent, mapOf(sent.slot to sent), 1_700_000_000L))
        // Same-second server conflict correction (different deleted state) is accepted.
        val corrected = like(1_700_000_000L, deleted = true)
        assertTrue(state.acceptsCorrection(corrected, mapOf(sent.slot to sent), 1_700_000_000L))
        // Phone clock ran far ahead and server clamped it to server time.
        val future = like(1_700_001_000L, deleted = false)
        val skewedState = SyncState().queue(listOf(future))
        val clamped = like(1_700_000_000L, deleted = true)
        assertTrue(skewedState.acceptsCorrection(clamped, mapOf(future.slot to future), 1_700_000_000L))
        assertEquals(1_700_000_000L, skewedState.applied(listOf(clamped)).versions[future.slot])
    }

    @Test fun progressDataSupportsXtokNasMediaKey() {
        val key = "0123456789abcdef01234567"
        val nasEntry = VideoEntry(
            id = "xtok-nas:$key",
            src = mediaAddress(key),
            poster = mediaAddress(key, cover = true),
            urlCd = "file_$key",
            title = "saved",
            provider = "xtok-nas",
        )
        val data = checkNotNull(progressData(PlaybackHistory.Record(nasEntry, 12_000L, 60_000L)))
        assertEquals(JsonPrimitive(key), data["media_key"])
        assertEquals(JsonPrimitive(12_000L), data["position_ms"])
        assertEquals(JsonPrimitive(60_000L), data["duration_ms"])
        assertEquals(JsonPrimitive(false), data["finished"])
    }
}
