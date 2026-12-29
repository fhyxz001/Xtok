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

/** Serialized SFMCompile WordPress HTML client (strictly scoped to sfmcompile.club). */
internal class SfmCompileClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Mutex()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L

    suspend fun load(
        board: SfmCompileBoard,
        page: Int = 1,
    ): SfmCompilePage = withContext(Dispatchers.IO) {
        lock.withLock {
            if (now() < blockedUntil) throw IOException("SFMCompile 已暂停请求，请稍后再试")
            if (now() < nextRequest) delay(nextRequest - now())
            nextRequest = now() + 1_200L
            val request = Request.Builder().url(board.pageUrl(page))
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "https://sfmcompile.club/")
                .header("User-Agent", MediaRepository.DESKTOP_UA)
                .build()
            try {
                val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
                val parsed = transport.newCall(request).readResponse { response ->
                    val body = response.body
                    if (response.code == 404) return@readResponse SfmCompilePage(emptyList(), null)
                    if (response.code == 403 || response.code == 429 || response.isRedirect ||
                        response.header("cf-mitigated") == "challenge"
                    ) {
                        blockedUntil = now() + 15 * 60_000
                        throw IOException("SFMCompile 限流或需要验证，已暂停请求")
                    }
                    if (!response.isSuccessful || body == null) throw IOException("SFMCompile 返回 HTTP ${response.code}")
                    if (body.source().request(2_097_153)) throw IOException("SFMCompile 响应超出大小限制")
                    parseSfmCompileHtml(body.string(), page)
                }
                backoff = 2_000L
                parsed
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
