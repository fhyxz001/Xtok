package com.tw.downloader.data.model

import com.tw.downloader.data.repository.ClipBoard
import com.tw.downloader.data.repository.parseClipPage
import com.tw.downloader.data.repository.parseIdolPage
import com.tw.downloader.data.repository.sharedData
import com.tw.downloader.data.repository.sharedId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

/** The samples come from the NAS repository (tests/fixtures/xtok/video-ids.json) and are shared by all three clients. */
class VideoIdentityTest {
    private val samples = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/xtok/video-ids.json")).readText(Charsets.UTF_8)) as JsonObject

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun each(source: String, check: (input: JsonObject, expected: String?, sample: JsonObject) -> Unit) {
        val rows = samples.getValue(source) as JsonArray
        assertTrue(rows.isNotEmpty())
        rows.forEach { row ->
            val sample = row as JsonObject
            check(sample.getValue("input") as JsonObject, (sample["id"] as? JsonPrimitive)?.contentOrNull, sample)
        }
    }

    @Test fun pektinoMatchesTheSharedSamples() = each(PEKTINO) { input, expected, _ ->
        assertEquals("$input", expected, pektinoVideoId(input.text("id"), input.text("url_cd"), input.text("url")))
    }

    @Test fun twiIdolMatchesTheSharedSamples() = each(TWI_IDOL) { input, expected, _ ->
        val row = JsonObject(input + ("bestVideoUrl" to JsonPrimitive("https://video.twimg.com/amplify_video/1/clip.mp4")))
        val page = parseIdolPage(buildJsonObject { put("items", JsonArray(listOf<JsonElement>(row))) }.toString())
        assertEquals("$input", expected, page.items.singleOrNull()?.id)
    }

    @Test fun twiClipMatchesTheSharedSamples() = each(TWI_CLIP) { input, expected, sample ->
        val raw = buildJsonObject { put("items", JsonArray(listOf<JsonElement>(input))) }.toString()
        // A page without a single valid row is reported as a changed format.
        val clip = try { parseClipPage(raw, ClipBoard.HEAT, 0).items.single() } catch (_: IOException) { null }
        assertEquals("$input", expected, clip?.id)
        if (clip == null) return@each
        assertEquals("$input", sample.text("url_cd"), clip.urlCd)
        val video = checkNotNull(clip.toMediaItem().toVideoEntry().nasVideo())
        assertEquals(clip.id, video.videoId)
        assertEquals(input.text("id"), video.clipId)
        assertEquals("https://twiclip.app/media/video/${video.clipId}", video.url)
    }

    @Test fun sfmCompileMatchesTheSharedSamples() = each(SFM_COMPILE) { input, expected, _ ->
        assertEquals("$input", expected, slugVideoId(input.text("slug")))
    }

    @Test fun everySourceAcceptsOnlyItsOwnAddresses() {
        assertTrue(sourceAccepts(PEKTINO, "https://www.pektino.com/files/a.mp4"))
        assertTrue(sourceAccepts(TWI_IDOL, "https://video.twimg.com/a/b.MP4?tag=12"))
        assertTrue(sourceAccepts(TWI_CLIP, "https://twiclip.app/media/video/x-1900000000000000002"))
        assertTrue(sourceAccepts(SFM_COMPILE, "https://sfmcompile.club/wp-content/uploads/2026/12/a.mp4"))

        assertFalse(sourceAccepts(TWI_IDOL, "https://pektino.com/files/a.mp4"))
        // The NAS resolves the redirect itself; an address that was already resolved is refused.
        assertFalse(sourceAccepts(TWI_CLIP, "https://video.twimg.com/a/b.mp4"))
        assertFalse(sourceAccepts(TWI_CLIP, "https://twiclip.app/media/video/x-19/../../admin"))
        assertFalse(sourceAccepts(SFM_COMPILE, "https://sfmcompile.club/other/a.mp4"))
        assertFalse(sourceAccepts(PEKTINO, "http://video.twimg.com/a/b.mp4"))
        assertFalse(sourceAccepts(PEKTINO, "https://video.twimg.com:8443/a/b.mp4"))
        assertFalse(sourceAccepts(PEKTINO, "https://user@video.twimg.com/a/b.mp4"))
        assertFalse(sourceAccepts(PEKTINO, "https://video.twimg.com/a/b.mp4#t=1"))
        assertFalse(sourceAccepts(PEKTINO, "https://video.twimg.com/a b.mp4"))
        assertFalse(sourceAccepts("unknown", "https://video.twimg.com/a/b.mp4"))
    }

    @Test fun oldLikesWithoutASourceNameAreRecognizedByAddress() {
        assertEquals(TWI_CLIP, VideoEntry("1", "https://twiclip.app/media/video/abcd").sourceId())
        assertEquals(SFM_COMPILE, VideoEntry("1", "https://sfmcompile.club/wp-content/uploads/a.mp4").sourceId())
        assertEquals(TWI_IDOL, VideoEntry("1", "https://video.twimg.com/a.mp4", tweetUrl = "https://x.com/i/web/status/1").sourceId())
        assertEquals(PEKTINO, VideoEntry("1", "https://video.twimg.com/a.mp4", urlCd = "abc").sourceId())
        assertEquals("", VideoEntry("1", "https://other.invalid/a.mp4").sourceId())
    }

    @Test fun aSnapshotSurvivesTheTripToTheNasAndBack() {
        val entry = VideoEntry(id = "1900000000000000001", src = "https://video.twimg.com/a.mp4", poster = "https://pbs.twimg.com/a.jpg",
            title = "title", durationSec = 31, postedAt = "2026-12-01T00:00:00Z", tweetUrl = "https://x.com/i/web/status/1900000000000000001",
            tweetAccount = "Alice", authorUrl = "https://x.com/Alice", provider = TWI_IDOL)
        assertEquals(entry, checkNotNull(entry.nasVideo()).toEntry())
    }

    @Test fun nothingReceivedIsTrustedOutsideTheKnownSources() {
        val video = NasVideo(source = PEKTINO, videoId = "ok", url = "https://video.twimg.com/a.mp4", thumbnail = "http://192.168.1.1/reboot",
            sourceUrl = "intent://scan", authorUrl = "file:///etc")
        val entry = checkNotNull(video.toEntry())
        assertEquals("", entry.poster)
        assertEquals("", entry.tweetUrl)
        assertEquals("", entry.authorUrl)
        assertNull(video.copy(url = "http://192.168.1.1/a.mp4").toEntry())
        assertNull(video.copy(videoId = "../../x").toEntry())
        assertNull(video.copy(source = "other").toEntry())
    }

    @Test fun oldHttpLinksMoveToTlsOnlyForThePublicSources() {
        assertEquals("https://video.twimg.com/a.mp4", secureMediaUrl("http://video.twimg.com/a.mp4"))
        assertEquals("http://192.168.1.10:2617/a", secureMediaUrl("http://192.168.1.10:2617/a"))
        assertEquals("http://twimg.com.example.invalid/a", secureMediaUrl("http://twimg.com.example.invalid/a"))
        assertEquals("content://media/1", secureMediaUrl("content://media/1"))
    }

    @Test fun onlyVideosAnotherDeviceCanOpenAreShared() {
        val online = VideoEntry("1900000000000000001", "https://video.twimg.com/a.mp4", provider = TWI_IDOL)
        assertEquals(online.id, online.sharedId())
        assertNotNull(online.sharedData())
        listOf(online.copy(isLocal = true), online.copy(isNas = true), online.copy(src = "http://192.168.1.5/a.mp4")).forEach {
            assertNull(it.sharedId())
            assertNull(it.sharedData())
        }
        val key = "0123456789abcdef01234567"
        val file = VideoEntry("xtok-nas:$key", "http://192.168.1.10:2617/api/xtok/library/$key", urlCd = "file_$key", provider = "xtok-nas")
        assertEquals("file_$key", file.sharedId())
        val data = checkNotNull(file.sharedData())
        assertEquals(key, data.text("media_key"))
        // The home address of the NAS is nobody else's business.
        assertFalse(data.toString().contains("192.168"))
    }
}
