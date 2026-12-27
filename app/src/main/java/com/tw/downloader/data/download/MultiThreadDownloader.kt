package com.tw.downloader.data.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Multi-threaded HTTP Range downloader.
 * - Probes once with `Range: bytes=0-0` (no extra HEAD round-trip).
 * - Uses a dynamic block queue so slow links never cause a long tail.
 * - Resumes within a block on transient errors (no wasted bytes) and reports real-time speed.
 * - Falls back to a single stream when Range is unsupported or file is small.
 */
object MultiThreadDownloader {

    data class DownloadProgress(
        val percent: Int,
        val bytesPerSec: Long,
        val downloadedBytes: Long,
        val totalBytes: Long,
    )

    private const val MIN_PARALLEL_BYTES = 2L * 1024 * 1024
    private const val MAX_ATTEMPTS = 5
    private val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"

    private class NonRangeResponseException : Exception("Server ignored Range")

    suspend fun downloadToFile(
        client: OkHttpClient,
        url: String,
        target: File,
        onProgress: suspend (DownloadProgress) -> Unit = {},
    ): Long = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        RandomAccessFile(target, "rw").use { raf ->
            downloadInternal(client, url, raf.channel, onProgress)
        }
    }

    private suspend fun downloadInternal(
        client: OkHttpClient,
        url: String,
        channel: FileChannel,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): Long {
        channel.truncate(0)
        val probe = probe(client, url)

        if (!probe.supportsRange || probe.totalBytes < MIN_PARALLEL_BYTES) {
            val total = downloadSingleStream(client, url, channel, onProgress)
            channel.truncate(total)
            return total
        }

        val total = probe.totalBytes
        val threads = when {
            total < 8L * 1024 * 1024 -> 4
            total < 64L * 1024 * 1024 -> 6
            else -> 8
        }
        val blockCount = (total / (256L * 1024)).toInt()
            .coerceIn(threads, threads * 8)
        val blockSize = (total + blockCount - 1) / blockCount

        val nextBlock = AtomicInteger(0)
        val doneBytes = AtomicLong(0)
        val lastDone = AtomicLong(0)
        val lastTickMs = AtomicLong(System.currentTimeMillis())

        try {
            coroutineScope {
                // Progress ticker on fixed cadence: smooth real-time speed without callback storms.
                val ticker = launch {
                    while (true) {
                        delay(180)
                        val now = System.currentTimeMillis()
                        val done = doneBytes.get()
                        val dt = (now - lastTickMs.get()).coerceAtLeast(1L)
                        val speed = ((done - lastDone.get()) * 1000L / dt).coerceAtLeast(0L)
                        lastDone.set(done)
                        lastTickMs.set(now)
                        val pct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                        onProgress(DownloadProgress(pct, speed, done, total))
                    }
                }

                try {
                    (0 until threads).map {
                        async(Dispatchers.IO) {
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val idx = nextBlock.getAndIncrement()
                                if (idx >= blockCount) break
                                var pos = idx.toLong() * blockSize
                                val endInclusive = minOf(total, (idx + 1L) * blockSize) - 1
                                var attempt = 0

                                while (pos <= endInclusive) {
                                    coroutineContext.ensureActive()
                                    try {
                                        val req = Request.Builder()
                                            .url(url)
                                            .header("User-Agent", userAgent)
                                            .header("Range", "bytes=$pos-$endInclusive")
                                            .build()
                                        client.newCall(req).execute().use { resp ->
                                            if (resp.code == 200) throw NonRangeResponseException()
                                            if (resp.code != 206) {
                                                throw IllegalStateException("HTTP ${resp.code}")
                                            }
                                            val body = resp.body ?: throw IllegalStateException("空响应")
                                            val input = body.byteStream()
                                            while (pos <= endInclusive) {
                                                coroutineContext.ensureActive()
                                                val want = minOf(buf.size.toLong(), endInclusive - pos + 1).toInt()
                                                val read = input.read(buf, 0, want)
                                                if (read < 0) break
                                                if (read == 0) continue
                                                val bb = ByteBuffer.wrap(buf, 0, read)
                                                while (bb.hasRemaining()) channel.write(bb, pos)
                                                pos += read
                                                doneBytes.addAndGet(read.toLong())
                                            }
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (nre: NonRangeResponseException) {
                                        throw nre
                                    } catch (e: Exception) {
                                        attempt++
                                        if (attempt >= MAX_ATTEMPTS) throw e
                                        delay(minOf(250L * attempt, 1500L))
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                } finally {
                    ticker.cancel()
                }
            }
        } catch (nre: NonRangeResponseException) {
            val total = downloadSingleStream(client, url, channel, onProgress)
            channel.truncate(total)
            return total
        }

        channel.truncate(total)
        onProgress(DownloadProgress(100, 0L, total, total))
        return total
    }

    private suspend fun downloadSingleStream(
        client: OkHttpClient,
        url: String,
        channel: FileChannel,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): Long {
        channel.truncate(0)
        var pos = 0L
        var lastEmitMs = 0L
        var lastDone = 0L
        var lastTime = System.currentTimeMillis()

        val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("空响应")
            val total = body.contentLength().takeIf { it > 0 } ?: -1L
            val input = body.byteStream()
            val buf = ByteArray(128 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buf)
                if (read < 0) break
                if (read == 0) continue
                val bb = ByteBuffer.wrap(buf, 0, read)
                while (bb.hasRemaining()) channel.write(bb, pos)
                pos += read

                val now = System.currentTimeMillis()
                if (now - lastEmitMs >= 200L) {
                    val dt = (now - lastTime).coerceAtLeast(1L)
                    val speed = ((pos - lastDone) * 1000L / dt).coerceAtLeast(0L)
                    lastEmitMs = now
                    lastDone = pos
                    lastTime = now
                    val pct = if (total > 0) ((pos * 100L) / total).toInt().coerceIn(0, 100) else 0
                    onProgress(DownloadProgress(pct, speed, pos, total))
                }
            }
            channel.truncate(pos)
            onProgress(DownloadProgress(100, 0L, pos, total.coerceAtLeast(pos)))
            return pos
        }
    }

    private data class Probe(val supportsRange: Boolean, val totalBytes: Long)

    private fun probe(client: OkHttpClient, url: String): Probe {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Range", "bytes=0-0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 206) {
                val range = resp.header("Content-Range").orEmpty()
                val total = range.substringAfterLast('/', "").trim().toLongOrNull()
                if (total != null && total > 0L) return Probe(true, total)
            }
            if (resp.code in 200..299) {
                val len = resp.body?.contentLength() ?: -1L
                return Probe(false, len)
            }
            throw IllegalStateException("HTTP ${resp.code}")
        }
    }
}
