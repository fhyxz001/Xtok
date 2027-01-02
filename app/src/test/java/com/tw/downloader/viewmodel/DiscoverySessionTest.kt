package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.SourceLinks
import com.tw.downloader.data.repository.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverySessionTest {
    private fun clipPage(id: String, offset: Int = 0) = ClipPage(
        listOf(parseClipPage("""{"items":[{"id":"$id"}]}""", ClipBoard.DAY, offset).items.single()),
        offset + 40,
    )

    private fun idolPage(id: String, cursor: String? = null) = IdolPage(
        listOf(MediaItem(id, "https://video.twimg.com/$id.mp4")),
        cursor,
    )

    @Test fun loadsSelectedSourceImmediatelyAndClearsOnClose() = runTest {
        var clipCalls = 0
        var idolCalls = 0
        val session = DiscoverySession(
            this,
            fetchClips = { _, _, _ -> clipCalls++; clipPage("one-item") },
            fetchIdols = { _, _, _, _ -> idolCalls++; idolPage("1900000000000000001") },
        )
        session.select(DiscoverySource.TWI_CLIP)
        advanceUntilIdle()
        assertEquals(1, clipCalls)
        assertEquals(0, idolCalls)

        session.select(DiscoverySource.TWI_IDOL)
        advanceUntilIdle()
        assertEquals(1, idolCalls)

        session.close()
        assertEquals(DiscoverySource.PEKTINO, session.source)
        assertNull(session.clips)
        assertTrue(session.idols.isEmpty())

        session.loadClips()
        session.loadIdols()
        advanceUntilIdle()
        assertEquals(1, clipCalls)
        assertEquals(1, idolCalls)
    }

    @Test fun switchingClipBoardsAndSortsCancelsStaleResultsAndCachesSeparately() = runTest {
        val requests = mutableListOf<Pair<ClipBoard, ClipSort>>()
        var now = 0L
        val session = DiscoverySession(
            this,
            fetchClips = { board, _, sort ->
                requests += board to sort
                if (board == ClipBoard.DAY) withContext(NonCancellable) { delay(50) }
                clipPage("clip-${board.code}-${sort.code}")
            },
            fetchIdols = { _, _, _, _ -> error("no idol requests") },
            now = { now },
        )
        session.select(DiscoverySource.TWI_CLIP)
        session.accept()
        runCurrent()
        session.showClips(ClipBoard.WEEK)
        advanceUntilIdle()
        assertFalse(session.loading)
        assertEquals("twiclip_clip-7d-rank", session.clips!!.items.single().id)

        session.changeClipSort(ClipSort.LIKES)
        advanceUntilIdle()
        assertEquals("twiclip_clip-7d-likes", session.clips!!.items.single().id)

        session.showClips(ClipBoard.MONTH, ClipSort.LIKES)
        advanceUntilIdle()
        session.showClips(ClipBoard.WEEK, ClipSort.LIKES)
        advanceUntilIdle()
        assertEquals(4, requests.size)

        now += 16 * 60_000
        session.select(DiscoverySource.PEKTINO)
        session.select(DiscoverySource.TWI_CLIP)
        advanceUntilIdle()
        assertEquals(5, requests.size)
    }

    @Test fun keepsPreviousClipPageOnFailureRetriesSameOffsetAndStopsOnDuplicates() = runTest {
        val offsets = mutableListOf<Int>()
        val session = DiscoverySession(
            this,
            fetchClips = { _, offset, _ ->
                offsets += offset
                if (offsets.size == 2) throw IOException("network")
                clipPage(if (offset == 0) "twixive-1900000000000000042" else "x-1900000000000000042-1", offset)
            },
            fetchIdols = { _, _, _, _ -> error("no idol requests") },
        )
        session.select(DiscoverySource.TWI_CLIP)
        session.accept()
        advanceUntilIdle()
        session.loadClips()
        session.loadClips()
        advanceUntilIdle()
        assertTrue(session.error.isNotEmpty())
        assertEquals("1900000000000000042", session.clips!!.items.single().id)

        session.loadClips()
        advanceUntilIdle()
        assertEquals(listOf(0, 40, 40), offsets)
        assertNull(session.clips!!.nextOffset)
        assertEquals(1, session.clips!!.items.size)
        assertTrue(session.error.isEmpty())
    }

    @Test fun idolPaginationCacheRandomBypassAndPlaybackCallbacks() = runTest {
        val calls = mutableListOf<Triple<IdolBoard, String?, String?>>()
        var now = 0L
        val session = DiscoverySession(
            this,
            fetchClips = { _, _, _ -> error("no clip requests") },
            fetchIdols = { board, _, cursor, seed ->
                calls += Triple(board, cursor, seed)
                when {
                    board == IdolBoard.RANDOM -> idolPage("1900000000000000099")
                    cursor == null -> idolPage("1900000000000000001", "30")
                    else -> idolPage("1900000000000000002", null)
                }
            },
            now = { now },
        )
        session.select(DiscoverySource.TWI_IDOL)
        session.accept()
        advanceUntilIdle()
        assertEquals(1, session.idols.size)
        assertEquals("30", session.idolNextCursor)

        session.loadIdols()
        advanceUntilIdle()
        assertEquals(2, session.idols.size)
        assertNull(session.idolNextCursor)

        val firstUrl = session.idols.first().url
        session.itemMissing(firstUrl)
        assertTrue(firstUrl in session.unavailable)
        session.itemReady(firstUrl, 12_310)
        assertTrue(session.unavailable.isEmpty())
        assertEquals(12L, session.idols.first().duration)

        session.showIdols(IdolBoard.MONTH)
        advanceUntilIdle()
        session.showIdols(IdolBoard.WEEK)
        advanceUntilIdle()
        assertEquals(3, calls.size) // WEEK served from cache
        assertEquals(12L, session.idols.first().duration)

        session.showIdols(IdolBoard.RANDOM)
        advanceUntilIdle()
        session.showIdols(IdolBoard.RANDOM)
        advanceUntilIdle()
        assertEquals(5, calls.size) // RANDOM bypasses cache
    }

    @Test fun resolvesClipTweetSourceAndUpdatesCache() = runTest {
        val session = DiscoverySession(
            this,
            fetchClips = { _, _, _ -> clipPage("twixive-1900000000000000007") },
            fetchIdols = { _, _, _, _ -> error("no idol requests") },
            resolveClipTweet = {
                SourceLinks("https://x.com/sample/status/1900000000000000777", "sample", "https://x.com/sample")
            },
        )
        session.select(DiscoverySource.TWI_CLIP)
        session.accept()
        advanceUntilIdle()
        val clip = session.clips!!.items.single()
        assertEquals("", clip.tweetUrl)

        var msg = ""
        session.resolveClipSource(clip) { msg = it }
        advanceUntilIdle()
        assertEquals("已补全原帖链接", msg)
        assertEquals("https://x.com/sample/status/1900000000000000777", session.clips!!.items.single().tweetUrl)
    }

    @Test fun closingCancelsSourceLookupsInsteadOfReportingOnAClosedList() = runTest {
        var finished = false
        val session = DiscoverySession(
            this,
            fetchClips = { _, _, _ -> clipPage("twixive-1900000000000000007") },
            fetchIdols = { _, _, _, _ -> error("no idol requests") },
            resolveClipTweet = {
                delay(1_000)
                finished = true
                SourceLinks("https://x.com/sample/status/1900000000000000777", "sample", "https://x.com/sample")
            },
        )
        session.select(DiscoverySource.TWI_CLIP)
        advanceUntilIdle()
        var msg = ""
        session.resolveClipSource(session.clips!!.items.single()) { msg = it }
        runCurrent()
        assertEquals(1, session.resolvingClipIds.size)
        session.close()
        advanceUntilIdle()
        assertFalse(finished)
        assertEquals("", msg)
        assertTrue(session.resolvingClipIds.isEmpty())
    }

    @Test fun measuredLengthReachesEverySourceThatListsNone() = runTest {
        val url = "https://sfmcompile.club/clip.mp4"
        val session = DiscoverySession(
            this,
            fetchClips = { _, _, _ -> error("no clip requests") },
            fetchIdols = { _, _, _, _ -> error("no idol requests") },
            fetchSFMCompile = { _, _ -> SfmCompilePage(listOf(MediaItem("d1", url)), null) },
        )
        session.select(DiscoverySource.SFM_COMPILE)
        advanceUntilIdle()
        assertNull(session.sfmItems.single().duration)
        session.itemReady(url, 8_900)
        assertEquals(8L, session.sfmItems.single().duration)
        assertEquals(8L, session.enrichEntry(com.tw.downloader.data.model.VideoEntry("d1", url)).durationSec)
    }
}
