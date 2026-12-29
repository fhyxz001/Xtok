package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.repository.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverySessionTest {
    private fun page(id: String, offset: Int = 0) = ClipPage(listOf(
        parseClipPage("""{"items":[{"id":"$id"}]}""", ClipBoard.DAY, offset).items.single(),
    ), offset + 40)

    @Test fun noBackgroundRequestsBeforeConfirmationOrAfterClosing() = runTest {
        var calls = 0
        val session = DiscoverySession(this, { _, _ -> calls++; page("one") })
        session.select(DiscoverySource.TWI_CLIP)
        session.loadClips()
        advanceUntilIdle()
        assertEquals(0, calls)
        session.accept()
        advanceUntilIdle()
        assertEquals(1, calls)
        session.close()
        assertFalse(session.accepted)
        assertEquals(DiscoverySource.PEKTINO, session.source)
        assertNull(session.clips)
        session.select(DiscoverySource.COS_XIVE)
        session.accept()
        advanceUntilIdle()
        assertEquals(1, calls)
    }

    @Test fun switchingBoardsCancelsStaleResultsAndKeepsCachesSeparate() = runTest {
        val requests = mutableListOf<ClipBoard>()
        var now = 0L
        val session = DiscoverySession(this, { board, _ ->
            requests += board
            if (board == ClipBoard.DAY) withContext(NonCancellable) { delay(50) }
            page(board.code)
        }, { now })
        session.select(DiscoverySource.TWI_CLIP)
        session.accept()
        runCurrent()
        session.showClips(ClipBoard.WEEK)
        advanceUntilIdle()
        assertFalse(session.loading)
        assertEquals("twiclip:7d", session.clips!!.items.single().id)
        session.showClips(ClipBoard.MONTH)
        advanceUntilIdle()
        session.showClips(ClipBoard.WEEK)
        advanceUntilIdle()
        assertEquals(3, requests.size)
        assertEquals("twiclip:7d", session.clips!!.items.single().id)
        now += 16 * 60_000
        session.select(DiscoverySource.PEKTINO)
        session.select(DiscoverySource.TWI_CLIP)
        advanceUntilIdle()
        assertEquals(4, requests.size)
    }

    @Test fun keepsPreviousPageOnFailureRetriesSameOffsetAndStopsOnAllDuplicates() = runTest {
        val offsets = mutableListOf<Int>()
        val session = DiscoverySession(this, { _, offset ->
            offsets += offset
            if (offsets.size == 2) throw IOException("network")
            page(if (offset == 0) "twixive-42" else "x-42-0", offset)
        })
        session.select(DiscoverySource.TWI_CLIP)
        session.accept()
        advanceUntilIdle()
        session.loadClips()
        session.loadClips()
        advanceUntilIdle()
        assertTrue(session.error.isNotEmpty())
        assertEquals("42", session.clips!!.items.single().id)
        session.loadClips()
        advanceUntilIdle()
        assertEquals(listOf(0, 40, 40), offsets)
        assertNull(session.clips!!.nextOffset)
        assertEquals(1, session.clips!!.items.size)
        assertTrue(session.error.isEmpty())
    }

    @Test fun lateDomReadsDoNotOverwriteOtherBoardsAndReadyDurationsAreCached() = runTest {
        val session = DiscoverySession(this, { _, _ -> error("no clip requests") })
        session.select(DiscoverySource.TWI_IDOL)
        session.accept()
        val item = MediaItem("123", "https://video.twimg.com/example.mp4")
        session.readIdols(IdolBoard.WEEK, listOf(item))
        session.idolMissing(item.url)
        assertTrue(item.url in session.unavailable)
        session.idolReady(item.url, 12_310)
        assertTrue(session.unavailable.isEmpty())
        session.showIdols(IdolBoard.MONTH)
        session.readIdols(IdolBoard.WEEK, listOf(item))
        assertTrue(session.idols.isEmpty())
        session.showIdols(IdolBoard.WEEK)
        assertEquals(12L, session.idols.single().duration)
        session.close()
        session.readIdols(IdolBoard.WEEK, listOf(item))
        assertTrue(session.idols.isEmpty())
    }

    @Test fun idolCooldownPersistsAcrossBoardAndSourceChanges() = runTest {
        val session = DiscoverySession(this, { _, _ -> error("no clip requests") }, { currentTime })
        session.select(DiscoverySource.TWI_IDOL)
        assertFalse(session.allowIdolPage())
        session.accept()
        assertTrue(session.allowIdolPage())
        session.showIdols(IdolBoard.MONTH)
        assertTrue(session.allowIdolPage())
        assertEquals(1_000L, currentTime)
        session.pauseIdolRequests()
        session.select(DiscoverySource.PEKTINO)
        session.select(DiscoverySource.TWI_IDOL)
        assertFalse(session.allowIdolPage())
        delay(15 * 60_000L)
        assertTrue(session.allowIdolPage())
    }
}
