package com.tw.downloader.data.repository

import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.toVideoEntry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MediaToolsTest {
    private fun file(uri: String, size: Long = 3) = LocalMediaItem("42", uri, "sample.mp4", "影片", size, 1,
        tweetAccount = "Carol", hasDownloadRecord = true)
    private val remote = VideoEntry(id = "42", src = "https://example.invalid/42.mp4", title = "影片", tweetAccount = "Carol")
    private val nas = VideoEntry(id = "nas:42", src = "smb://a/media.mkv", isNas = true, nasSourceKey = "conn")

    @Test fun albumsShareDownloadIdentityButKeepIndependentMembershipAndOrder() {
        val list = Library().name(null, "电影").edit(FAVORITES) { it.add(listOf(remote, file("uri").toVideoEntry(), nas)) }
            .edit(LATER) { it.add(listOf(remote)) }
        assertEquals(2, list[FAVORITES]!!.videos.size)
        val custom = list.albums.last().id
        val moved = list.edit(FAVORITES) { it.move(nas.likeKey, 0) }.transfer(FAVORITES, setOf(remote.likeKey, nas.likeKey), custom)
        assertEquals(listOf(nas, remote), moved[custom]!!.videos)
        assertEquals(listOf(remote), moved[LATER]!!.videos)
        assertTrue(moved[FAVORITES]!!.videos.isEmpty())
        assertEquals(moved, moved.delete(FAVORITES))
        assertEquals(moved, moved.transfer(custom, setOf(remote.likeKey), "missing"))
        assertEquals(moved, Json.decodeFromString<Library>(Json.encodeToString(moved)))
        assertTrue(runCatching { list.name(null, " 电影 ") }.isFailure)
    }

    @Test fun multipleTermsSearchFileAuthorAndAlbumWithoutDuplicatingDownloads() {
        val library = Library().edit(FAVORITES) { it.add(listOf(remote, nas)) }
        fun search(q: String, tab: SearchScope) = searchLibrary(q, tab, library, listOf(file("uri")), listOf(remote))
        assertTrue(search("@car  sample  42", SearchScope.ALL).single().video.isLocal)
        assertEquals(remote, search("影片", SearchScope.ONLINE).single().video)
        assertEquals(2, search("默认收藏", SearchScope.SAVED).size)
        assertEquals(nas, search("media", SearchScope.NAS).single().video)
        assertTrue(search("影片", SearchScope.AUTHOR).isEmpty())
        assertTrue(search("car", SearchScope.AUTHOR).single().video.isLocal)
        assertTrue(search("@  ", SearchScope.ALL).isEmpty())
    }

    @Test fun searchHistoryIsExplicitBoundedAndPrivateModeDoesNotWrite() {
        val lib = (1..18).fold(Library()) { l, i -> l.rememberSearch("test$i", false) }
        assertEquals(12, lib.recent.size)
        assertEquals(lib, lib.rememberSearch("secret", true))
        assertEquals(12, lib.rememberSearch("TEST8", false).recent.size)
        assertEquals("TEST8", lib.rememberSearch("TEST8", false).recent.first())
    }

    @Test fun fullHashSkipsUnreadableShortOrUniqueSizedFiles() = runBlocking {
        val files = listOf("a", "a", "b", "same-size", "denied", "short").map { file(it) } + file("unique", 5)
        val scan = findDuplicates(files, { uri ->
            when (uri) {
                "unique" -> throw AssertionError("must not open")
                "denied" -> throw SecurityException()
                "short" -> "ab".byteInputStream()
                "same-size" -> "abd".byteInputStream()
                else -> "abc".byteInputStream()
            }
        })
        assertEquals(listOf("a", "b"), scan.groups.single().map { it.uri })
        assertEquals(2, scan.skipped)
    }

    @Test fun markOnlySavedEntriesUnavailableAndClearAfterRecovery() {
        val saved = Library().edit(LATER) { it.add(listOf(remote)) }
        assertEquals(saved, saved.availability(nas.likeKey, true))
        val missing = saved.availability(remote.likeKey, true)
        assertTrue(remote.likeKey in missing.unavailable)
        assertEquals(saved, missing.availability(remote.likeKey, false))
    }
}
