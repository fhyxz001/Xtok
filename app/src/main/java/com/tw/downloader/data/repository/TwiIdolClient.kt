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

/** Serialized TwiIdol JSON API client inheriting the app's OkHttp proxy settings. */
internal class TwiIdolClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Mutex()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L

    suspend fun load(
        board: IdolBoard,
        limit: Int = 30,
        cursor: String? = null,
        seed: String? = null,
    ): IdolPage = withContext(Dispatchers.IO) {
        lock.withLock {
            if (now() < blockedUntil) throw IOException("TwiIdol 已暂停请求，请稍后再试")
            if (now() < nextRequest) delay(nextRequest - now())
            nextRequest = now() + 1_000
            val request = Request.Builder().url(board.apiUrl(limit, cursor, seed))
                .header("Accept", "application/json")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.7")
                .header("Referer", "https://www.twiidol.com/zh-cn/ranking")
                .header("User-Agent", MediaRepository.DESKTOP_UA).build()
            try {
                val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
                val page = transport.newCall(request).readResponse { response ->
                    val body = response.body
                    if (response.code == 403 || response.code == 429 || response.isRedirect ||
                        response.header("cf-mitigated") == "challenge" || body?.contentType()?.subtype == "html") {
                        blockedUntil = now() + 15 * 60_000
                        throw IOException("TwiIdol 限流或需要验证，已暂停请求")
                    }
                    if (!response.isSuccessful || body == null) throw IOException("TwiIdol 返回 HTTP ${response.code}")
                    if (body.source().request(1_048_577)) throw IOException("TwiIdol 响应超出大小限制")
                    parseIdolPage(body.string())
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
}
