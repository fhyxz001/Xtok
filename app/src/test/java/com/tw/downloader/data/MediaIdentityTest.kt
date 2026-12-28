package com.tw.downloader.data

import com.tw.downloader.data.local.HistorySnapshot
import com.tw.downloader.data.model.AuthorRecord
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.data.nas.NasConnection
import com.tw.downloader.data.nas.NasEntry
import com.tw.downloader.data.nas.NasProtocol
import com.tw.downloader.data.nas.cacheKey
import org.junit.Assert.*
import org.junit.Test

class MediaIdentityTest {
    @Test fun historyMatchesAliasAndNormalizesAuthorEvenOutsideRecentRecords() {
        val snapshot = HistorySnapshot(
            statuses = mapOf("new" to VideoStatus.DELETED, "old" to VideoStatus.DOWNLOADED),
            follows = listOf(AuthorRecord("alice", "Alice", "follow")),
        )
        val item = snapshot.enrich(MediaItem("new", "url", urlCd = "old", tweetAccount = " @Alice "))
        assertTrue(item.downloaded)
        assertFalse(item.deletedBefore)
        assertEquals(AuthorRelation.FOLLOW, item.authorRelation)
        assertTrue(snapshot.records.isEmpty())
    }

    @Test fun reapplyingHistoryClearsStaleFlagsWithoutLosingSource() {
        val item = MediaItem("id", "url", downloaded = true, ignored = true, tweetUrl = "tweet")
        val result = HistorySnapshot(statuses = mapOf("id" to VideoStatus.DELETED)).enrich(item)
        assertFalse(result.downloaded)
        assertFalse(result.ignored)
        assertTrue(result.deletedBefore)
        assertEquals("tweet", result.tweetUrl)
    }

    @Test fun nasCacheIsScopedToEndpointUserAndFileVersion() {
        val conn = NasConnection("id", "NAS", NasProtocol.SMB, "server", 445, username = "user")
        val file = NasEntry("file.mp4", "file.mp4", false, 100, 42)
        val key = file.cacheKey(conn)
        assertEquals(key, file.cacheKey(conn.copy(name = "alias")))
        assertNotEquals(key, file.cacheKey(conn.copy(host = "other")))
        assertNotEquals(key, file.cacheKey(conn.copy(username = "another")))
        assertNotEquals(key, file.copy(modifiedMs = 100).cacheKey(conn))
        assertNotEquals(key, file.copy(size = 300).cacheKey(conn))
    }
}
