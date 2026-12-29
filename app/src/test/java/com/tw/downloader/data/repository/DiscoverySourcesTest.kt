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

    @Test fun removesCosXiveAndMapsRealBoardsAndParameters() {
        assertEquals(
            listOf(
                DiscoverySource.PEKTINO,
                DiscoverySource.TWI_IDOL,
                DiscoverySource.TWI_CLIP,
                DiscoverySource.IWARA,
                DiscoverySource.SFM_COMPILE,
                DiscoverySource.RULE34_VIDEO,
            ),
            DiscoverySource.entries,
        )
        assertEquals(
            "https://twiclip.app/api/clips?board=7d&sort=likes&offset=40&likes=0",
            ClipBoard.WEEK.apiUrl(40, ClipSort.LIKES),
        )
        // heat & newest always use rank sort
        assertEquals(
            "https://twiclip.app/api/clips?board=heat&sort=rank&offset=0&likes=0",
            ClipBoard.HEAT.apiUrl(0, ClipSort.LIKES),
        )
        assertEquals(
            "https://twiclip.app/api/clips?board=newest&sort=rank&offset=20&likes=0",
            ClipBoard.NEWEST.apiUrl(20, ClipSort.DURATION),
        )
        assertEquals(listOf("heat", "1d", "7d", "30d", "newest", "all"), ClipBoard.entries.map { it.code })

        assertTrue(IdolBoard.DAY.apiUrl(30).contains("metric=downloads"))
        assertTrue(IdolBoard.DAY.apiUrl(30).contains("range=24h"))
        assertTrue(IdolBoard.WEEK_LIKES.apiUrl(30, cursor = "30").contains("metric=likes"))
        assertTrue(IdolBoard.WEEK_LIKES.apiUrl(30, cursor = "30").contains("cursor=30"))
        assertTrue(IdolBoard.LATEST.apiUrl(30).startsWith("https://www.twiidol.com/api/history?"))
        assertTrue(IdolBoard.RANDOM.apiUrl(30, seed = "42").contains("random=1&seed=42"))
    }

    @Test fun clipRanksPlaybackUrlsAndSafeIdsAreConsistent() {
        val page = parseClipPage(fixture("twiclip"), ClipBoard.WEEK, 40)
        assertNull(page.nextOffset)
        assertEquals(listOf(41, 43, 44, 45), page.items.map { it.rank })
        val (first, second, third, fourth) = page.items
        assertEquals("1900000000000000001", first.id)
        assertEquals("twixive-1900000000000000001", first.clipId)
        assertEquals("https://twiclip.app/media/video/twixive-1900000000000000001", first.videoUrl)
        assertEquals("https://twiclip.app/media/cover/twixive-1900000000000000001", first.thumbnail)
        assertEquals("https://x.com/example_one", first.authorUrl)
        assertEquals("", first.tweetUrl) // twixive ID is mediaId, resolved lazily via /tweet/
        assertEquals(4551L, first.duration)
        assertEquals(221L, first.views)
        assertFalse(first.estimated)

        assertTrue(second.estimated)
        assertEquals(3400L, second.likes)
        assertNull(second.duration)
        assertNull(second.views)

        assertEquals("twiclip_pektino-aB3_9Z", third.id)
        assertFalse(third.id.contains(':'))
        assertEquals("aB3_9Z", third.urlCd)
        assertEquals("", third.tweetUrl)

        assertEquals("https://x.com/example/status/1900000000000000003", fourth.tweetUrl)
        assertEquals("example", fourth.author)
        assertEquals("https://x.com/example", fourth.authorUrl)
        val playable = fourth.toMediaItem()
        assertEquals(fourth.videoUrl, playable.url)
        assertEquals(fourth.thumbnail, playable.thumbnail)
    }

    @Test fun offsetCountsRawRowsAndRespectsNewestPageSize() {
        val rows = (1..40).joinToString { """{"id":"x-1000000000000000001-$it"}""" }
        val page = parseClipPage("""{"items":[$rows],"total":81}""", ClipBoard.DAY, 40)
        assertEquals(40, page.items.size)
        assertEquals(80, page.nextOffset)
        assertNull(parseClipPage("""{"items":[$rows],"total":80}""", ClipBoard.DAY, 40).nextOffset)

        val newestRows = (1..20).joinToString { """{"id":"clip-item-$it"}""" }
        assertEquals(20, parseClipPage("""{"items":[$newestRows],"total":50}""", ClipBoard.NEWEST, 0).nextOffset)
    }

    @Test fun skipsMalformedRowsAndRejectsUntrustedPages() {
        val raw = """{"items":[{},null,{"id":"../media"},{"id":"valid_clip","author":"a/b","likes":"≈1,234",
            "duration_seconds":"—","caption":"@someone","page":"https://twihub.link/posts/valid_clip"}]}"""
        val row = parseClipPage(raw, ClipBoard.ALL, 0).items.single()
        assertEquals("twiclip_valid_clip", row.id)
        assertEquals(1234L, row.likes)
        assertTrue(row.estimated)
        assertTrue(row.author.isBlank())
        assertTrue(row.tweetUrl.isBlank()) // twihub.link must never leak as tweetUrl
        assertNull(row.duration)
        assertThrows(IOException::class.java) { parseClipPage("{}", ClipBoard.DAY, 0) }
    }

    @Test fun idolRankingParserUsesTweetIdentityDedupsAndNeverSpoofsMetrics() {
        val page = parseIdolPage(fixture("twiidol-ranking"))
        assertEquals("30", page.nextCursor)
        assertEquals(2, page.items.size)
        val first = page.items.first()
        assertEquals("1900000000000000001", first.id)
        assertTrue(first.url.startsWith("https://video.twimg.com/") && first.url.contains(".mp4"))
        assertEquals("Example Idol One", first.title)
        assertEquals("example_one", first.tweetAccount)
        assertEquals("https://x.com/example_one", first.authorUrl)
        assertEquals("https://x.com/i/web/status/1900000000000000001", first.tweetUrl)
        assertEquals("", first.postedAt) // updatedAt must NOT spoof postedAt
        assertNull(first.duration)
        assertNull(first.pv)
        assertNull(first.favorite)

        val second = page.items.last()
        assertEquals("@example_two", second.title)
        assertEquals("2026-12-21T05:50:03.905Z", second.postedAt)

        assertTrue(parseIdolPage("""{"ok":true,"items":[],"nextCursor":null}""").items.isEmpty())
    }

    @Test fun idolParserRejectsUntrustedMediaUrlsAndAcceptsEpochTs() {
        val raw = """{"ok":true,"items":[
            {"tweetId":"1900000000000000010","bestVideoUrl":"https://video.twimg.com.invalid/1.mp4"},
            {"tweetId":"1900000000000000011","bestVideoUrl":"http://video.twimg.com/1.mp4"},
            {"tweetId":"1900000000000000012","bestVideoUrl":"https://video.twimg.com/media/ok.mp4","ts":1798497601483,"userName":"ok_user"}
        ],"nextCursor":null}"""
        val items = parseIdolPage(raw).items
        assertEquals(1, items.size)
        assertEquals("1900000000000000012", items.single().id)
        assertTrue(items.single().postedAt.startsWith("2026-"))
    }

    @Test fun stopsOnAccessRestrictionsWithoutRetryOrRedirect() = runTest {
        for (code in listOf(403, 429, 302, 200)) {
            var clipCalls = 0
            val clipTransport = OkHttpClient.Builder().addInterceptor { chain ->
                clipCalls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                    .message("restricted").header("Location", "https://ads.invalid/")
                    .body("<html>challenge</html>".toResponseBody("text/html".toMediaType())).build()
            }.build()
            var now = 0L
            val clipClient = TwiClipClient({ clipTransport }, { now })
            assertTrue(runCatching { clipClient.load(ClipBoard.DAY, 0) }.exceptionOrNull() is IOException)
            now += 60_000
            assertTrue(runCatching { clipClient.load(ClipBoard.WEEK, 40) }.exceptionOrNull() is IOException)
            assertEquals(1, clipCalls)

            var idolCalls = 0
            val idolTransport = OkHttpClient.Builder().addInterceptor { chain ->
                idolCalls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                    .message("restricted").header("Location", "https://ads.invalid/")
                    .body("<html>challenge</html>".toResponseBody("text/html".toMediaType())).build()
            }.build()
            var idolNow = 0L
            val idolClient = TwiIdolClient({ idolTransport }, { idolNow })
            assertTrue(runCatching { idolClient.load(IdolBoard.WEEK) }.exceptionOrNull() is IOException)
            idolNow += 60_000
            assertTrue(runCatching { idolClient.load(IdolBoard.MONTH) }.exceptionOrNull() is IOException)
            assertEquals(1, idolCalls)
        }
    }

    @Test fun successfulHttpResponsesAndLazyTweetResolution() = runTest {
        val clipTransport = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            if (url.contains("/tweet/")) {
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302)
                    .message("Found").header("Location", "https://x.com/example_one/status/1900000000000000999")
                    .body("".toResponseBody("text/html".toMediaType())).build()
            } else {
                assertEquals(ClipBoard.WEEK.apiUrl(40, ClipSort.LIKES), url)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(fixture("twiclip").toResponseBody("application/json".toMediaType())).build()
            }
        }.build()
        val clipClient = TwiClipClient({ clipTransport })
        val clipPage = clipClient.load(ClipBoard.WEEK, 40, ClipSort.LIKES)
        assertEquals(4, clipPage.items.size)
        val links = clipClient.resolveTweet("twixive-1900000000000000001")
        assertEquals("https://x.com/example_one/status/1900000000000000999", links.tweetUrl)
        assertEquals("example_one", links.tweetAccount)

        val idolTransport = OkHttpClient.Builder().addInterceptor { chain ->
            assertEquals(IdolBoard.WEEK.apiUrl(30), chain.request().url.toString())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(fixture("twiidol-ranking").toResponseBody("application/json".toMediaType())).build()
        }.build()
        val idolPage = TwiIdolClient({ idolTransport }).load(IdolBoard.WEEK)
        assertEquals(2, idolPage.items.size)
        assertEquals("30", idolPage.nextCursor)
    }
}
