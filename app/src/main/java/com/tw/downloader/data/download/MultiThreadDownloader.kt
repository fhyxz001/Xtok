package com.tw.downloader.data.download

import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

object MultiThreadDownloader {
    data class DownloadProgress(
        val percent: Int,
        val bytesPerSec: Long,
        val downloadedBytes: Long,
        val totalBytes: Long,
    )

    private const val MIN_PARALLEL_BYTES = 2L * 1024 * 1024
    private const val MAX_ATTEMPTS = 5
    private const val BUFFER_SIZE = 128 * 1024
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
    private val contentRange = Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)
    private class RestartAsStream : Exception()
    private data class Probe(val total: Long, val validator: String?)

    suspend fun downloadToFile(
        client: OkHttpClient,
        url: String,
        target: File,
        onProgress: suspend (DownloadProgress) -> Unit = {},
    ): Long = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT).header("Accept-Encoding", "identity").build()
        target.parentFile?.mkdirs()
        RandomAccessFile(target, "rw").use { file ->
            file.setLength(0)
            val transfer = Transfer(client, request, file.channel)
            val size = coroutineScope {
                val ticker = launch { transfer.reportProgress(onProgress) }
                try {
                    transfer.run()
                } finally {
                    ticker.cancel()
                }
            }
            check(size > 0 && file.length() == size) { "下载文件长度异常" }
            onProgress(DownloadProgress(100, 0, size, size))
            size
        }
    }

    private class Transfer(
        private val client: OkHttpClient,
        private val request: Request,
        private val channel: FileChannel,
    ) {
        private val done = AtomicLong()
        @Volatile private var total = -1L

        suspend fun reportProgress(emit: suspend (DownloadProgress) -> Unit) {
            var lastBytes = 0L
            var lastTick = System.nanoTime()
            while (true) {
                delay(200)
                val now = System.nanoTime()
                val bytes = done.get()
                val expected = total
                val elapsedMs = ((now - lastTick) / 1_000_000).coerceAtLeast(1)
                val speed = (bytes - lastBytes).coerceAtLeast(0) * 1000 / elapsedMs
                val percent = if (expected > 0) (bytes * 100.0 / expected).toInt().coerceIn(0, 99) else 0
                emit(DownloadProgress(percent, speed, bytes, expected))
                lastBytes = bytes
                lastTick = now
            }
        }

        suspend fun run(): Long {
            val first = request.newBuilder().header("Range", "bytes=0-0").build()
            val probe = client.newCall(first).readResponse { response ->
                when (response.code) {
                    200 -> {
                        // The server ignored Range: consume this response, don't download it twice.
                        copyStream(response)
                        null
                    }
                    206 -> Probe(response.rangeTotal(0, 0) ?: -1, response.validator())
                    416 -> Probe(-1, null)
                    else -> error("HTTP ${response.code}")
                }
            } ?: return done.get()

            if (probe.total >= MIN_PARALLEL_BYTES) {
                total = probe.total
                try {
                    downloadBlocks(probe)
                    check(done.get() == total) { "分片下载不完整" }
                    return total
                } catch (_: RestartAsStream) {
                    // coroutineScope has joined every writer. Never mix a new response with old blocks.
                    channel.truncate(0)
                    done.set(0)
                }
            }
            client.newCall(request).readResponse { copyStream(it) }
            return done.get()
        }

        private fun copyStream(response: Response) {
            check(response.code == 200 && response.header("Content-Range") == null) {
                "未收到完整文件（HTTP ${response.code}）"
            }
            val body = checkNotNull(response.body) { "空响应" }
            total = body.contentLength()
            val input = body.byteStream()
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                write(buffer, read, done.get())
            }
            if (total >= 0 && done.get() != total) throw EOFException("文件长度与响应不符")
        }

        private suspend fun downloadBlocks(probe: Probe) = coroutineScope {
            val threads = when {
                total < 8L * 1024 * 1024 -> 4
                total < 64L * 1024 * 1024 -> 6
                else -> 8
            }
            val count = (total / (256 * 1024)).coerceIn(threads.toLong(), threads * 8L).toInt()
            val blockSize = (total - 1) / count + 1
            val next = AtomicInteger()
            repeat(threads) {
                launch {
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= count) break
                        val start = index * blockSize
                        val end = if (index == count - 1) total - 1 else start + blockSize - 1
                        downloadBlock(start, end, probe, buffer)
                    }
                }
            }
        }

        private suspend fun downloadBlock(start: Long, end: Long, probe: Probe, buffer: ByteArray) {
            var pos = start
            var failures = 0
            while (pos <= end) {
                coroutineContext.ensureActive()
                val part = request.newBuilder().header("Range", "bytes=$pos-$end").apply {
                    probe.validator?.let { header("If-Range", it) }
                }.build()
                try {
                    client.newCall(part).readResponse { response ->
                        if (response.code >= 500) throw IOException("HTTP ${response.code}")
                        if (response.code != 206 || response.rangeTotal(pos, end) != probe.total ||
                            (probe.validator != null && response.validator() != probe.validator)
                        ) throw RestartAsStream()
                        val input = checkNotNull(response.body) { "空响应" }.byteStream()
                        while (pos <= end) {
                            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), end - pos + 1).toInt())
                            if (read <= 0) throw EOFException("分片提前结束")
                            write(buffer, read, pos)
                            pos += read
                        }
                    }
                } catch (error: IOException) {
                    coroutineContext.ensureActive()
                    if (++failures >= MAX_ATTEMPTS) throw error
                    delay(250L * failures)
                }
            }
        }

        private fun write(buffer: ByteArray, length: Int, offset: Long) {
            val data = ByteBuffer.wrap(buffer, 0, length)
            while (data.hasRemaining()) {
                check(channel.write(data, offset + data.position()) > 0) { "无法写入下载文件" }
            }
            done.addAndGet(length.toLong())
        }
    }

    private fun Response.rangeTotal(start: Long, end: Long): Long? {
        val parts = contentRange.matchEntire(header("Content-Range").orEmpty().trim())?.groupValues ?: return null
        if (parts[1].toLongOrNull() != start || parts[2].toLongOrNull() != end) return null
        val length = body?.contentLength() ?: -1L
        if (length >= 0 && length != end - start + 1) return null
        return parts[3].toLongOrNull()?.takeIf { it > end }
    }

    private fun Response.validator(): String? =
        header("ETag")?.takeUnless { it.startsWith("W/") } ?: header("Last-Modified")
}
