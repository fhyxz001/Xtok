package com.tw.downloader.data.repository

import com.tw.downloader.data.model.*
import com.tw.downloader.data.nas.*
import com.tw.downloader.ui.theme.AppTheme
import com.tw.downloader.viewmodel.PlaybackHistory
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PersonalMediaTest {
    private fun clip(id: String, author: String) = MediaItem(id, "https://media.invalid/$id.mp4", tweetAccount = author)
    private val first = clip("one", "@Test")
    private val second = clip("two", "test")
    private val third = clip("three", "other")
    private val video = first.toVideoEntry()

    @Test fun preferenceLearningIsBoundedAndDoesNotLearnNasOrPersonalFiles() {
        val interests = Interests().signal(video, 3, true).signal(video, 3, true)
        assertEquals(10, interests.authors["test"])
        assertEquals(listOf(video.likeKey), interests.finished)
        assertEquals(interests, interests.signal(video.copy(isNas = true), 10))
        assertEquals(interests, interests.signal(video.copy(isLocal = true), 10))
        assertEquals(-24, interests.signal(video, -100).authors["test"])
    }

    @Test fun recommendationsDiversifyAndExcludeBlockedAndIgnored() {
        val candidates = listOf(first, second, third, clip("blocked", "test").copy(authorRelation = AuthorRelation.BLOCK),
            clip("hidden", "favorite").copy(ignored = true))
        val result = recommend(candidates, Interests().signal(video, 15), 7, 0)
        assertEquals(3, result.size)
        assertEquals(third, result[1])
        assertEquals(second, recommend(candidates, Interests().signal(video, 15, true), 7, 0).first())
        assertEquals(third, recommend(listOf(first, third), Interests().signal(video, -10), 7, 0).first())
    }

    @Test fun marksSortedUpdatedAndDeletedByVideoAndPosition() {
        val key = video.likeKey
        val a = TimeMark(1000, "begin")
        val b = TimeMark(3000, "end")
        val library = Library().mark(key, b).mark(key, a).mark(key, a.copy(note = "start"))
        assertEquals(listOf("start", "end"), library.marks[key]!!.map { it.note })
        assertEquals(listOf(b), library.mark(key, a, true).marks[key])
        assertTrue(library.mark(key, a, true).mark(key, b, true).marks.isEmpty())
    }

    private val sample = AppBackup(1, Library().name(null, "Travel", video).mark(video.likeKey, TimeMark(100, "point")),
        listOf(LikeRecord(video, 1)), listOf(PlaybackHistory.Record(video, 100, 5000)), PlayerPrefs(mode = PlayMode.LIST), AppTheme.BLACK)

    @Test fun backupRoundtripAndRepeatedImportKeepsExistingContent() {
        val recovered = Json.decodeFromString<AppBackup>(Json.encodeToString(sample.portable())).validated(emptyList())
        assertEquals(sample, recovered)
        val current = Library().name(null, "Travel", second.toVideoEntry()).mark(video.likeKey, TimeMark(100, "mine"))
        val merged = current.mergeBackup(recovered.library)
        assertEquals(merged, merged.mergeBackup(recovered.library))
        assertEquals(2, merged.albums.single { it.name == "Travel" }.videos.size)
        assertEquals("mine", merged.marks.getValue(video.likeKey).single().note)
    }

    @Test fun backupRejectsUnsupportedOrInvalidInputBeforeMerge() {
        assertTrue(runCatching { sample.copy(version = 2).validated(emptyList()) }.isFailure)
        assertTrue(runCatching { sample.copy(player = PlayerPrefs(playbackRate = 99f)).validated(emptyList()) }.isFailure)
        val invalid = sample.copy(likes = listOf(LikeRecord(video.copy(src = "file:///tmp/file"), 0)))
        assertTrue(runCatching { invalid.validated(emptyList()) }.isFailure)
    }

    @Test fun backupRebuildsNasSourcesUsingOnlyExistingConnections() {
        val conn = NasConnection("id", "home", NasProtocol.WEBDAV, "nas.invalid", 443, true, password = "test-secret")
        val item = NasEntry("a/b.mp4", "b.mp4", false).video(conn)
        val safe = sample.copy(likes = listOf(LikeRecord(item, 0))).portable()
        val json = Json.encodeToString(safe)
        assertFalse(json.contains(conn.host))
        assertFalse(json.contains(conn.password))
        assertTrue(safe.validated(listOf(conn.copy(username = "different"))).likes.isEmpty())
        val unknown = safe.copy(likes = listOf(LikeRecord(item.copy(src = "https://other.invalid/path"), 0)))
        assertEquals(item, unknown.validated(listOf(conn)).likes.single().video)
    }

    @Test fun backupRebuildsXtokNasVideoAndCoverFromMediaKey() {
        val key = "0123456789abcdef01234567"
        val forged = VideoEntry(
            id = "forged-id",
            src = "http://192.168.1.99:2617/api/xtok/library/$key",
            poster = "http://evil.invalid/track.jpg",
            urlCd = "file_$key",
            title = "saved",
            tweetAccount = "@alice",
            tweetUrl = "http://insecure.invalid/post",
            provider = "xtok-nas",
        )
        val safe = sample.copy(likes = listOf(LikeRecord(forged, 0))).portable()
        val json = Json.encodeToString(safe)
        assertFalse(json.contains("192.168.1.99"))
        assertFalse(json.contains("evil.invalid"))
        val restored = safe.validated(emptyList()).likes.single().video
        assertEquals("xtok-nas:$key", restored.id)
        assertEquals(mediaAddress(key), restored.src)
        assertEquals(mediaAddress(key, cover = true), restored.poster)
        assertEquals("file_$key", restored.urlCd)
        assertEquals("alice", restored.tweetAccount)
        assertEquals("", restored.tweetUrl)
    }
}
