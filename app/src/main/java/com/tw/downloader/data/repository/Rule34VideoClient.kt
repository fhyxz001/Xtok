package com.tw.downloader.data.repository

import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Serialized Rule34Video KVS-style async HTML client with lazy detail enrichment cache (≤2h). */
internal class Rule34VideoClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class CachedDetail(val playUrl: String, val author: String, val created: Long)

    private val lock = Mutex()
    private val detailCache = mutableMapOf<String, CachedDetail>()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L

    suspend fun load(
        board: Rule34VideoBoard,
        page: Int = 1,
    ): Rule34VideoPage = withContext(Dispatchers.IO) {
        lock.withLock {
            checkCircuit()
            throttle(1_000L)
            val html = executeGet(board.apiUrl(page, now()))
            parseRule34VideoList(html, page)
        }
    }

    /** Lazily resolves the IP-bound mp4 URL from the detail page on device. */
    suspend fun resolvePlayUrl(detailUrl: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        if (!detailUrl.startsWith("https://rule34video.com/video/")) return@withContext null
        lock.withLock {
            detailCache[detailUrl]?.takeIf { now() - it.created < 2 * 60 * 60_000L }?.let {
                return@withContext it.playUrl to it.author
            }
            checkCircuit()
            throttle(1_000L)
            val html = executeGet(detailUrl)
            val parsed = parseRule34VideoDetail(html) ?: return@withContext null
            detailCache[detailUrl] = CachedDetail(parsed.first, parsed.second, now())
            parsed
        }
    }

    private fun checkCircuit() {
        if (now() < blockedUntil) throw IOException("Rule34Video 已暂停请求，请稍后再试")
    }

    private suspend fun throttle(minGapMs: Long) {
        if (now() < nextRequest) delay(nextRequest - now())
        nextRequest = now() + minGapMs
    }

    private suspend fun executeGet(url: String): String {
        val req = Request.Builder().url(url)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Referer", "https://rule34video.com/")
            .header("User-Agent", MediaRepository.DESKTOP_UA)
            .build()
        return try {
            val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
            val text = transport.newCall(req).readResponse { response ->
                val body = response.body
                if (response.code == 403 || response.code == 429 || response.isRedirect ||
                    response.header("cf-mitigated") == "challenge"
                ) {
                    blockedUntil = now() + 15 * 60_000
                    throw IOException("Rule34Video 限流或需要验证，已暂停请求")
                }
                if (!response.isSuccessful || body == null) throw IOException("Rule34Video 返回 HTTP ${response.code}")
                if (body.source().request(2_097_153)) throw IOException("Rule34Video 响应超出大小限制")
                body.string()
            }
            backoff = 2_000L
            text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            blockedUntil = maxOf(blockedUntil, now() + backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
            throw e
        }
    }
}
