package com.tw.downloader.data.repository

import com.tw.downloader.data.model.SourceLinks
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

/** Serialize TwiClip API and lazy source-redirect requests. No retries or alternate hosts. */
internal class TwiClipClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Mutex()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L
    private val tweetCache = LinkedHashMap<String, SourceLinks>()

    suspend fun load(
        board: ClipBoard,
        offset: Int,
        sort: ClipSort = ClipSort.RANK,
    ): ClipPage = withContext(Dispatchers.IO) {
        lock.withLock {
            if (now() < blockedUntil) throw IOException("TwiClip 已暂停请求，请稍后再试")
            if (now() < nextRequest) delay(nextRequest - now())
            nextRequest = now() + 1_000
            val request = Request.Builder().url(board.apiUrl(offset, sort))
                .header("Accept", "application/json")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
                .header("Referer", "https://twiclip.app/")
                .header("User-Agent", MediaRepository.DESKTOP_UA).build()
            try {
                val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
                val page = transport.newCall(request).readResponse { response ->
                    val body = response.body
                    if (response.code == 403 || response.code == 429 || response.isRedirect ||
                        response.header("cf-mitigated") == "challenge" || body?.contentType()?.subtype == "html") {
                        blockedUntil = now() + 15 * 60_000
                        throw IOException("TwiClip 限流或需要验证，已暂停请求")
                    }
                    if (!response.isSuccessful || body == null) throw IOException("TwiClip 返回 HTTP ${response.code}")
                    if (body.source().request(1_048_577)) throw IOException("TwiClip 响应超出大小限制")
                    parseClipPage(body.string(), board, offset)
                }
                backoff = 2_000L
                page
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                blockedUntil = maxOf(blockedUntil, now() + backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
                throw e
            }
        }
    }

    /** Lazily resolve a clip's real X status URL via `/tweet/{clipId}` 302 Location. */
    suspend fun resolveTweet(clipId: String): SourceLinks = withContext(Dispatchers.IO) {
        val clean = clipId.trim()
        if (!Regex("^[A-Za-z0-9_-]{4,128}$").matches(clean)) {
            throw IOException("无效的 TwiClip 条目标识")
        }
        lock.withLock {
            tweetCache[clean]?.let { return@withLock it }
            if (now() < blockedUntil) throw IOException("TwiClip 已暂停请求，请稍后再试")
            if (now() < nextRequest) delay(nextRequest - now())
            nextRequest = now() + 1_000
            val request = Request.Builder().url("https://twiclip.app/tweet/$clean")
                .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                .header("Referer", "https://twiclip.app/")
                .header("User-Agent", MediaRepository.DESKTOP_UA).build()
            val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
            val links = transport.newCall(request).readResponse { response ->
                if (response.code == 403 || response.code == 429 || response.header("cf-mitigated") == "challenge") {
                    blockedUntil = now() + 15 * 60_000
                    throw IOException("TwiClip 限流或需要验证，已暂停请求")
                }
                val location = response.header("Location").orEmpty()
                parseTrustedXPost(location)
            }
            if (links.tweetUrl.isNotEmpty()) {
                if (tweetCache.size >= 128) {
                    val first = tweetCache.keys.firstOrNull()
                    if (first != null) tweetCache.remove(first)
                }
                tweetCache[clean] = links
            }
            links
        }
    }
}
