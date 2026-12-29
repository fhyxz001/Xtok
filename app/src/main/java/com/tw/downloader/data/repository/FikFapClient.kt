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
import java.util.UUID

/** Serialized FikFap JSON API client using anonymous client-generated UUID header. */
internal class FikFapClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val anonymousId: String = UUID.randomUUID().toString(),
) {
    private val lock = Mutex()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L

    suspend fun load(
        board: FikFapBoard,
        amount: Int = 20,
        afterId: String? = null,
    ): FikFapPage = withContext(Dispatchers.IO) {
        lock.withLock {
            if (now() < blockedUntil) throw IOException("FikFap 已暂停请求，请稍后再试")
            if (now() < nextRequest) delay(nextRequest - now())
            nextRequest = now() + 1_000
            val request = Request.Builder()
                .url(board.apiUrl(amount, afterId))
                .header("Accept", "application/json")
                .header("Authorization-Anonymous", anonymousId)
                .header("Referer", "https://fikfap.com/")
                .header("User-Agent", MediaRepository.DESKTOP_UA)
                .build()
            try {
                val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
                val page = transport.newCall(request).readResponse { response ->
                    val body = response.body
                    if (response.code == 403 || response.code == 429 || response.code == 451 ||
                        response.header("cf-mitigated") == "challenge" || body?.contentType()?.subtype == "html"
                    ) {
                        blockedUntil = now() + 15 * 60_000
                        throw IOException("FikFap 限流或需要验证（HTTP ${response.code}），已暂停请求")
                    }
                    if (!response.isSuccessful || body == null) {
                        throw IOException("FikFap 返回 HTTP ${response.code}")
                    }
                    if (body.source().request(2_097_153)) {
                        throw IOException("FikFap 响应超出大小限制")
                    }
                    parseFikFapPage(body.string(), amount)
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
