package com.tw.downloader.data

import com.tw.downloader.data.nas.*
import com.tw.downloader.data.repository.*
import com.tw.downloader.viewmodel.NasBatchResult
import com.tw.downloader.viewmodel.runNasBatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class NasLibraryTest {
    private val conn = NasConnection("id", "home", NasProtocol.WEBDAV, "nas.invalid", 443, true, "media")
    private fun entry(path: String, folder: Boolean = false, modified: Long = 0) =
        NasEntry(path, path.substringAfterLast('/'), folder, size = 3, modifiedMs = modified)

    @Test fun nestedRootsAreVisitedOnceAndOnlyImmediateChildrenAreAccepted() = runBlocking {
        val visited = mutableListOf<String>()
        val result = scanNas(setOf("A", "A/B", "C"), { path ->
            visited += path
            when (path) {
                "A" -> listOf(entry("A/B", true), entry("A/one.mp4"), entry("A/readme.txt"), entry("A/..", true), entry("AB/other.mp4"))
                "A/B" -> listOf(entry("A/B/two.mkv", modified = 10), entry("A/B/two.mkv", modified = 10))
                "C" -> listOf(entry("C/one.mp4"))
                else -> error("not in scan")
            }
        })
        assertEquals(3, visited.size)
        assertEquals(listOf("A/B/two.mkv", "A/one.mp4", "C/one.mp4"), result.map { it.path })
        val videos = result.map { it.video(conn) }
        assertEquals(3, videos.distinctBy { it.likeKey }.size)
        assertEquals("A/B/two.mkv", searchLibrary("A/B two", SearchScope.NAS, Library(), emptyList(), videos).single().video.nasPath)
    }

    @Test fun failedSubtreeDoesNotProducePartialResult() = runBlocking {
        val failure = runCatching { scanNas(setOf(""), {
            if (it == "offline") throw IOException()
            listOf(entry("good.webm"), entry("offline", true))
        }) }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun droppingRootKeepsExplicitChildrenAndOfflineVersions() {
        val a = entry("A/one.mp4")
        val b = entry("A/B/two.mp4")
        val index = NasIndex(setOf("A", "A/B"), listOf(a, b), mapOf(a.cacheKey(conn) to a))
        val restored = Json.decodeFromString<NasIndex>(Json.encodeToString(index))
        assertEquals(listOf(b), restored.removeRoot("A").videos)
        assertEquals(listOf(a), restored.removeRoot("A").offline.values.toList())
        assertNotEquals(a.cacheKey(conn), a.copy(size = 4).cacheKey(conn))
        assertNotEquals(a.cacheKey(conn), a.cacheKey(conn.copy(username = "other")))
        assertFalse(under("AB/one.mp4", "A"))
    }

    @Test fun uploadDestinationIsAlwaysWithinSelectedDirectory() {
        assertEquals("相册/片段 1.mp4", uploadPath("相册", "片段 1.mp4"))
        for (name in listOf("a/b.mp4", "..\\b.mp4", "..", "", "x.txt", ".hidden.mp4", "a:b.avi")) {
            assertTrue(name, runCatching { uploadPath("videos", name) }.isFailure)
        }
        assertTrue(runCatching { uploadPath("../other", "test.mp4") }.isFailure)
    }

    @get:Rule val files = TemporaryFolder()
    private val payload = byteArrayOf(1, 2, 3)
    private val requests = mutableListOf<Request>()
    private fun server(bytes: ByteArray = payload, moveCode: Int = 201) = NasTransfer(conn, OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request()
            requests += req
            val status = when (req.method) {
                "PUT" -> {
                    val buffer = Buffer()
                    req.body!!.writeTo(buffer)
                    assertArrayEquals(payload, buffer.readByteArray())
                    201
                }
                "GET" -> 200
                "MOVE" -> moveCode
                "DELETE" -> 204
                else -> error("unexpected method")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(status).message("test")
                .body(bytes.toResponseBody()).build()
        }.build())

    @Test fun davUploadVerifiesBeforeNoOverwriteMove() = runBlocking {
        server().uploadInput(payload.inputStream(), files.newFile(), "album", "new movie.mp4")
        assertEquals(listOf("PUT", "GET", "MOVE"), requests.map { it.method })
        assertEquals("*", requests.first().header("If-None-Match"))
        assertEquals("F", requests.last().header("Overwrite"))
        assertEquals("https://nas.invalid:443/media/album/new%20movie.mp4", requests.last().header("Destination"))
        assertEquals(1, requests.map { it.url }.distinct().size)
    }

    @Test fun davConflictOrMismatchedContentsOnlyCleanOwnStagingFile() = runBlocking {
        for (transfer in listOf(server(byteArrayOf(1, 2, 4)), server(moveCode = 412))) {
            requests.clear()
            assertTrue(runCatching { transfer.uploadInput(payload.inputStream(), files.newFile(), "", "a.mp4") }.isFailure)
            assertEquals("DELETE", requests.last().method)
            assertTrue(requests.first().url.encodedPath.endsWith(".part"))
            assertEquals(requests.first().url, requests.last().url)
            assertTrue(requests.none { it.url.encodedPath.endsWith("a.mp4") })
        }
    }

    @Test fun batchUploadsEachUniqueFileAndContinuesAfterNameConflict() = runBlocking {
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = runNasBatch(listOf("one.mp4", "one.mp4", "exists.mp4", "last.mp4"), { current, total ->
            progress += current to total
        }) { name ->
            server(moveCode = if (name == "exists.mp4") 412 else 201)
                .uploadInput(payload.inputStream(), files.newFile(), "album", name)
        }
        assertEquals(NasBatchResult(completed = 2, failed = 1), result)
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), progress)
        val moves = requests.filter { it.method == "MOVE" }
        assertEquals(listOf("one.mp4", "exists.mp4", "last.mp4").map { "https://nas.invalid:443/media/album/$it" },
            moves.map { it.header("Destination") })
        assertTrue(moves.all { it.header("Overwrite") == "F" })
        assertTrue(requests.single { it.method == "DELETE" }.url.encodedPath.endsWith(".part"))
    }

    @Test fun batchCancellationDoesNotAttemptRemainingFiles() = runBlocking {
        val attempted = mutableListOf<Int>()
        val failure = runCatching {
            runNasBatch(listOf(1, 2, 3), { _, _ -> }) {
                attempted += it
                if (it == 2) throw CancellationException("stop")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(listOf(1, 2), attempted)
    }

    @Test fun rejectTruncatedDownloads() = runBlocking {
        val temp = files.newFile()
        assertTrue(runCatching { server().download(entry("a.mp4").copy(size = 5), temp) }.isFailure)
        server().download(entry("a.mp4"), temp)
        assertArrayEquals(payload, temp.readBytes())
    }
}
