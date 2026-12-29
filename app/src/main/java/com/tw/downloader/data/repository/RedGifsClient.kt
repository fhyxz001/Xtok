package com.tw.downloader.data.repository

import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Serialized RedGIFs v2 JSON API client with anonymous bearer token caching. */
internal class RedGifsClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val lock = Mutex()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L
    private var bearerToken: String? = null

    suspend fun load(
        board: RedGifsBoard,
        page: Int = 1,
        count: Int = 30,
    ): RedGifsPage = withContext(Dispatchers.IO) {
        lock.withLock {
            if (now() < blockedUntil) throw IOException("RedGIFs 已暂停请求，请稍后再试")
            val token = bearerToken ?: fetchTemporaryTokenLocked()
            try {
                fetchPageLocked(board, page, count, token)
            } catch (e: UnauthorizedRedGifsException) {
                bearerToken = null
                val refreshed = fetchTemporaryTokenLocked()
                fetchPageLocked(board, page, count, refreshed)
            }
        }
    }

    private suspend fun throttle() {
        if (now() < nextRequest) delay(nextRequest - now())
        nextRequest = now() + 1_000
    }

    private suspend fun fetchTemporaryTokenLocked(): String {
        throttle()
        val request = Request.Builder()
            .url("https://api.redgifs.com/v2/auth/temporary")
            .header("Accept", "application/json")
            .header("User-Agent", MediaRepository.DESKTOP_UA)
            .build()
        try {
            val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
            val token = transport.newCall(request).readResponse { response ->
                val body = response.body
                if (response.code == 403 || response.code == 429 || response.code == 451 ||
                    response.header("cf-mitigated") == "challenge" || body?.contentType()?.subtype == "html"
                ) {
                    blockedUntil = now() + 15 * 60_000
                    throw IOException("RedGIFs 地区限制或限流（HTTP ${response.code}），已暂停请求")
                }
                if (!response.isSuccessful || body == null) {
                    throw IOException("RedGIFs 鉴权返回 HTTP ${response.code}")
                }
                val json = Json.parseToJsonElement(body.string()) as? JsonObject
                (json?.get("token") as? JsonPrimitive)?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("RedGIFs 未返回有效 token")
            }
            bearerToken = token
            backoff = 2_000L
            return token
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            blockedUntil = maxOf(blockedUntil, now() + backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
            throw e
        }
    }

    private suspend fun fetchPageLocked(
        board: RedGifsBoard,
        page: Int,
        count: Int,
        token: String,
    ): RedGifsPage {
        throttle()
        val request = Request.Builder()
            .url(board.apiUrl(page, count))
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
            .header("Referer", "https://www.redgifs.com/")
            .header("User-Agent", MediaRepository.DESKTOP_UA)
            .build()
        try {
            val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
            val result = transport.newCall(request).readResponse { response ->
                val body = response.body
                if (response.code == 401) throw UnauthorizedRedGifsException()
                if (response.code == 403 || response.code == 429 || response.code == 451 ||
                    response.header("cf-mitigated") == "challenge" || body?.contentType()?.subtype == "html"
                ) {
                    blockedUntil = now() + 15 * 60_000
                    throw IOException("RedGIFs 地区限制或限流（HTTP ${response.code}），已暂停请求")
                }
                if (!response.isSuccessful || body == null) {
                    throw IOException("RedGIFs 返回 HTTP ${response.code}")
                }
                if (body.source().request(2_097_153)) {
                    throw IOException("RedGIFs 响应超出大小限制")
                }
                parseRedGifsPage(body.string(), page, count)
            }
            backoff = 2_000L
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnauthorizedRedGifsException) {
            throw e
        } catch (e: Exception) {
            blockedUntil = maxOf(blockedUntil, now() + backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
            throw e
        }
    }

    private class UnauthorizedRedGifsException : IOException("RedGIFs token 已过期")
}
