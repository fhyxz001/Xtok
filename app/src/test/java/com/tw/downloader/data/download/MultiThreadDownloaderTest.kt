package com.tw.downloader.data.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

class MultiThreadDownloaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val target by lazy { folder.newFile() }
    private val url = "https://media.invalid/video.mp4"
    private val bytes = ByteArray(2 * 1024 * 1024 + 101) { (it % 251).toByte() }
    private val calls = ConcurrentLinkedQueue<String>()

    private fun client(handler: (Request, String?) -> Response) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")?.removePrefix("bytes=")
            calls.add(range ?: "full")
            handler(request, range)
        }.build()

    private fun Request.reply(data: ByteArray, range: String? = null, etag: String = "v1"): Response =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).message("test")
            .code(if (range == null) 200 else 206).header("ETag", "\"$etag\"")
            .apply { if (range != null) header("Content-Range", "bytes $range/${bytes.size}") }
            .body(data.toResponseBody()).build()

    private fun Request.partial(range: String, etag: String = "v1"): Response {
        val (start, end) = range.split('-').map { it.toInt() }
        return reply(bytes.copyOfRange(start, end + 1), range, etag)
    }

    @Test fun ignoredRangeReusesFirstResponseAndTruncatesTarget() = runBlocking {
        target.writeBytes(bytes)
        val stream = byteArrayOf(6, 2, 3)
        val client = client { request, _ -> request.reply(stream) }
        assertEquals(3L, MultiThreadDownloader.downloadToFile(client, url, target))
        assertArrayEquals(stream, target.readBytes())
        assertEquals(listOf("0-0"), calls.toList())
    }

    @Test fun parallelRangesAssembleExactContentAndReportCompletionOnce() = runBlocking {
        val client = client { request, range ->
            if (range != "0-0") assertEquals("\"v1\"", request.header("If-Range"))
            request.partial(checkNotNull(range))
        }
        val progress = mutableListOf<Int>()
        MultiThreadDownloader.downloadToFile(client, url, target) { progress += it.percent }
        assertEquals(100, progress.last())
        assertEquals(1, progress.count { it == 100 })
        assertArrayEquals(bytes, target.readBytes())
        assertFalse(calls.contains("full"))
    }

    @Test fun wrongRangeRestartsWithoutMixingBlocks() = runBlocking {
        val client = client { request, range ->
            when (range) {
                null -> request.reply(bytes)
                "0-0" -> request.partial(range)
                else -> request.reply(byteArrayOf(42), "1-1")
            }
        }
        MultiThreadDownloader.downloadToFile(client, url, target)
        assertArrayEquals(bytes, target.readBytes())
        assertEquals(1, calls.count { it == "full" })
    }

    @Test fun changedValidatorDiscardsPartialFile() = runBlocking {
        val client = client { request, range ->
            when (range) {
                null -> request.reply(byteArrayOf(22))
                "0-0" -> request.partial(range)
                else -> request.partial(range, "v2")
            }
        }
        MultiThreadDownloader.downloadToFile(client, url, target)
        assertArrayEquals(byteArrayOf(22), target.readBytes())
    }

    @Test fun emptyOrPartialFullResponseNeverReportsSuccess() = runBlocking {
        for (partial in listOf(false, true)) {
            val client = client { request, _ ->
                if (!partial) request.reply(byteArrayOf()) else request.partial("0-0")
            }
            var completed = false
            val error = runCatching {
                MultiThreadDownloader.downloadToFile(client, url, target) { completed = it.percent == 100 }
            }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertFalse(completed)
        }
    }

    @Test fun shortRangeResumesAtFirstMissingByte() = runBlocking {
        val client = client { request, range ->
            val part = checkNotNull(range)
            if (part.startsWith("0-") && part != "0-0") {
                val length = part.substringAfter('-').toLong() + 1
                val truncated = Buffer().write(bytes, 0, 713).asResponseBody(contentLength = length)
                request.partial(part).newBuilder().body(truncated).build()
            } else request.partial(part)
        }
        MultiThreadDownloader.downloadToFile(client, url, target)
        assertTrue(calls.any { it.startsWith("713-") })
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun repeatedPrematureEofStopsAfterFiveAttempts() = runBlocking {
        val client = client { request, range ->
            val part = checkNotNull(range)
            if (part.startsWith("0-") && part != "0-0") {
                val length = part.substringAfter('-').toLong() + 1
                request.reply(byteArrayOf(), part).newBuilder().body(Buffer().asResponseBody(contentLength = length)).build()
            } else request.partial(part)
        }
        val failure = runCatching {
            withTimeout(6500) { MultiThreadDownloader.downloadToFile(client, url, target) }
        }.exceptionOrNull()
        assertTrue(failure is java.io.EOFException)
        assertEquals(5, calls.count { it.startsWith("0-") && it != "0-0" })
    }

    @Test fun cancellingAProbeClosesTheActiveCall() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = AtomicBoolean()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(Unit)
            val deadline = System.nanoTime() + 3_000_000_000L
            while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            cancelled.set(chain.call().isCanceled())
            throw IOException("closed")
        }.build()
        val job = launch { MultiThreadDownloader.downloadToFile(client, url, target) }
        withTimeout(2000) { started.await(); job.cancelAndJoin() }
        assertTrue(cancelled.get())
    }
    @Test fun interruptedTransferRestoresEachRangeOnNextInvocation() = runBlocking {
        val journal = folder.newFile()
        val received = CompletableDeferred<Unit>()
        val first = client { request, part ->
            val range = checkNotNull(part)
            if (range.startsWith("0-") && range != "0-0") {
                val length = range.substringAfter('-').toLong() + 1
                val body = Buffer().write(bytes, 0, 713).asResponseBody(contentLength = length)
                request.partial(range).newBuilder().body(body).build()
            } else {
                if (range.startsWith("713-")) {
                    received.complete(Unit)
                    throw IOException("interrupt at byte 713")
                }
                request.partial(range)
            }
        }
        val job = launch { MultiThreadDownloader.downloadToFile(first, url, target, journal) }
        withTimeout(5000) { received.await(); job.cancelAndJoin() }
        assertTrue(journal.length() > 0)
        calls.clear()
        var space = -1L
        val next = client { request, part -> request.partial(checkNotNull(part)) }
        MultiThreadDownloader.downloadToFile(next, url, target, journal, { space = it })
        assertTrue(space < bytes.size)
        assertTrue(calls.any { it.startsWith("713-") })
        assertFalse(calls.any { it.startsWith("0-") && it != "0-0" })
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun staleOrDamagedJournalCannotReuseOldBytes() = runBlocking {
        val journal = folder.newFile()
        val original = client { request, part -> request.partial(checkNotNull(part)) }
        MultiThreadDownloader.downloadToFile(original, url, target, journal)
        java.util.Arrays.fill(bytes, 17.toByte())
        val replacement = client { request, part -> request.partial(checkNotNull(part), "new") }
        MultiThreadDownloader.downloadToFile(replacement, url, target, journal)
        assertArrayEquals(bytes, target.readBytes())
        journal.writeText("incomplete")
        target.writeBytes(ByteArray(bytes.size))
        MultiThreadDownloader.downloadToFile(replacement, url, target, journal)
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun unvalidatedRangesFallBackToFullResponseAndDiscardCheckpoint() = runBlocking {
        val journal = folder.newFile()
        target.writeBytes(bytes)
        val client = client { request, part ->
            if (part == null) request.reply(byteArrayOf(11, 12))
            else request.partial(part).newBuilder().removeHeader("ETag").build()
        }
        MultiThreadDownloader.downloadToFile(client, url, target, journal)
        assertEquals(listOf("0-0", "full"), calls.toList())
        assertFalse(journal.exists())
        assertArrayEquals(byteArrayOf(11, 12), target.readBytes())
    }
}
