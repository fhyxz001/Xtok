package com.tw.downloader.data.repository

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DiscoverySourcesTest {
    private fun fixture(name: String) = checkNotNull(javaClass.getResource("/sources/$name.json")).readText()

    @Test fun mapsBoardsToRealParametersNotPageNumbersOrAnAllTimeIdolRanking() {
        assertEquals("https://twiclip.app/api/clips?board=7d&sort=rank&offset=40", ClipBoard.WEEK.apiUrl(40))
        assertEquals(listOf("1d", "7d", "30d", "all"), ClipBoard.entries.map { it.code })
        assertTrue(IdolBoard.WEEK.url.endsWith("metric=likes&range=1w"))
        assertTrue(IdolBoard.MONTH.url.endsWith("metric=likes&range=1m"))
        assertTrue(IdolBoard.YEAR.url.endsWith("metric=likes&range=1y"))
        assertTrue(IdolBoard.DOWNLOADS.url.endsWith("metric=downloads&range=1m"))
    }

    @Test fun clipRanksAndLinksUseOriginalRankEvenAfterDeduplication() {
        val page = parseClipPage(fixture("twiclip"), ClipBoard.WEEK, 40)
        assertNull(page.nextOffset)
        assertEquals(listOf(41, 43, 44, 45), page.items.map { it.rank })
        val (first, second, third, fourth) = page.items
        assertEquals("1900000000000000001", first.id)
        assertEquals("https://twiclip.app/?view=7d&clip=twixive-${first.id}&position=41", first.detailUrl)
        assertEquals("https://twiclip.app/media/cover/twixive-${first.id}", first.thumbnail)
        assertEquals("example_one", first.author)
        assertEquals(4551L, first.duration)
        assertEquals(221L, first.views)
        assertFalse(first.estimated)
        assertTrue(second.estimated)
        assertEquals(3400L, second.likes)
        assertNull(second.duration)
        assertNull(second.views)
        assertEquals("twiclip:pektino-aB3_9Z", third.id)
        assertEquals("", third.tweetUrl)
        assertEquals("https://x.com/i/web/status/1900000000000000003", fourth.tweetUrl)
    }

    @Test fun offsetCountsRawRowsAndStopsAtTotal() {
        val rows = (1..40).joinToString { """{"id":"x-123-$it"}""" }
        val page = parseClipPage("""{"items":[$rows],"total":81}""", ClipBoard.DAY, 40)
        assertEquals(1, page.items.size)
        assertEquals(80, page.nextOffset)
        assertNull(parseClipPage("""{"items":[$rows],"total":80}""", ClipBoard.DAY, 40).nextOffset)
    }

    @Test fun skipsMalformedRowsAndNeverUsesUpstreamAsPlaybackUrl() {
        val raw = """{"items":[{},null,{"id":"../media"},{"id":"abc","author":"a/b","likes":"≈1,234",
            "duration_seconds":"—","caption":"X · 1900000000000000004","page":"https://ads.invalid/example/status/1"}]}"""
        val row = parseClipPage(raw, ClipBoard.ALL, 0).items.single()
        assertEquals("1900000000000000004", row.id)
        assertEquals(1234L, row.likes)
        assertTrue(row.estimated)
        assertTrue(row.author.isBlank())
        assertNull(row.duration)
        assertTrue(row.detailUrl.startsWith("https://twiclip.app/"))
        assertThrows(IOException::class.java) { parseClipPage("{}", ClipBoard.DAY, 0) }
    }

    @Test fun idolArticlesUseTweetIdentityKeepOrderAndNeverInventMetrics() {
        val rows = parseIdolArticles(fixture("twiidol-articles"))
        assertEquals(2, rows.size)
        val first = rows.first()
        assertEquals("1900000000000000001", first.id)
        assertTrue(first.url.endsWith(".mp4?tag=1"))
        assertEquals("example_one", first.tweetAccount)
        assertTrue(first.thumbnail.startsWith("https://pbs.twimg.com/"))
        assertNull(first.duration)
        assertNull(first.pv)
        assertNull(first.favorite)
        assertEquals("", rows.last().authorUrl)
        assertTrue(parseIdolArticles("[]").isEmpty())
    }

    @Test fun rejectsAdsUnsafeUrlsAndUntrustedAuthorsOrCovers() {
        val video = "https://video.twimg.com/media/1.mp4"
        val post = "https://x.com/i/web/status/1"
        fun article(url: String, tweet: String = post) = parseIdolArticles("""[{"video":"$url","tweet":"$tweet",
          "image":"https://pbs.twimg.com.invalid/image", "author":"https://fake.invalid/zh-cn/idol/bad"}]""")
        listOf("https://video.twimg.com.invalid/1.mp4", "http://video.twimg.com/1.mp4", "file:///1.mp4",
            "https://evil@video.twimg.com/1.mp4", "https://video.twimg.com:8443/1.mp4",
            "https://video.twimg.com/path?url=1.mp4").forEach { assertTrue(article(it).isEmpty()) }
        assertTrue(article(video, "https://ads.invalid/i/web/status/1").isEmpty())
        assertTrue(article(video).single().thumbnail.isEmpty())
        assertTrue(article(video).single().tweetAccount.isEmpty())
    }

    @Test fun stopsOnAccessRestrictionsWithoutRetryOrRedirect() = runTest {
        for (code in listOf(403, 429, 302, 200)) {
            var calls = 0
            val transport = OkHttpClient.Builder().addInterceptor { chain ->
                calls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                    .message("restricted").header("Location", "https://ads.invalid/")
                    .body("<html>challenge</html>".toResponseBody("text/html".toMediaType())).build()
            }.build()
            var now = 0L
            val client = TwiClipClient({ transport }, { now })
            assertTrue(runCatching { client.load(ClipBoard.DAY, 0) }.exceptionOrNull() is IOException)
            now += 60_000
            assertTrue(runCatching { client.load(ClipBoard.WEEK, 40) }.exceptionOrNull() is IOException)
            assertEquals(1, calls)
        }
    }

    @Test fun successfulHttpResponseUsesExplicitBoardAndOffset() = runTest {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals(ClipBoard.WEEK.apiUrl(40), chain.request().url.toString())
            assertEquals("application/json", chain.request().header("Accept"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(fixture("twiclip").toResponseBody("application/json".toMediaType())).build()
        }.build()
        val page = TwiClipClient({ transport }).load(ClipBoard.WEEK, 40)
        assertEquals(4, page.items.size)
        assertEquals(41, page.items.first().rank)
    }
}
