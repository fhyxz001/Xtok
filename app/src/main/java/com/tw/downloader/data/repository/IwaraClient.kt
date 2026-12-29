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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Serialized Iwara JSON API client with on-demand signed fileUrl resolution. */
internal class IwaraClient(
    private val client: () -> OkHttpClient,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val apiBase: String = "https://apiq.iwara.tv",
    private val siteHeader: String = "www.iwara.tv",
    private val versionSalt: String = "mSvL05GfEmeEmsEYfGCnVpEjYgTJraJN",
) {
    private val lock = Mutex()
    private var nextRequest = Long.MIN_VALUE
    private var blockedUntil = Long.MIN_VALUE
    private var backoff = 2_000L

    suspend fun load(
        board: IwaraBoard,
        page: Int = 0,
        limit: Int = 32,
    ): IwaraPage = withContext(Dispatchers.IO) {
        lock.withLock {
            checkCircuit()
            throttle(800L)
            val url = "$apiBase/videos?rating=all&sort=${board.sort}&page=${page.coerceAtLeast(0)}&limit=${limit.coerceIn(1, 50)}"
            val raw = fetchJson(url)
            parseIwaraPage(raw, page, limit)
        }
    }

    /** Resolves a playable direct mp4 URL on device for an Iwara video ID. */
    suspend fun resolvePlayUrl(videoId: String): String? = withContext(Dispatchers.IO) {
        val rawId = videoId.removePrefix("iwara_").trim()
        if (rawId.isEmpty()) return@withContext null
        lock.withLock {
            checkCircuit()
            throttle(400L)
            val detailRaw = fetchJson("$apiBase/video/$rawId")
            val detail = Json.parseToJsonElement(detailRaw) as? JsonObject ?: return@withContext null
            val fileUrl = (detail["fileUrl"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.startsWith("https://") } ?: return@withContext null
            val xVersion = iwaraXVersion(fileUrl, versionSalt) ?: return@withContext null
            val req = Request.Builder().url(fileUrl)
                .header("Accept", "application/json")
                .header("X-Version", xVersion)
                .header("Referer", "https://www.iwara.tv/")
                .header("User-Agent", MediaRepository.DESKTOP_UA)
                .build()
            val sourcesRaw = executeRequest(req)
            parseIwaraVideoSources(sourcesRaw)
        }
    }

    private fun checkCircuit() {
        if (now() < blockedUntil) throw IOException("Iwara 已暂停请求，请稍后再试")
    }

    private suspend fun throttle(minGapMs: Long) {
        if (now() < nextRequest) delay(nextRequest - now())
        nextRequest = now() + minGapMs
    }

    private suspend fun fetchJson(url: String): String {
        val req = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("X-Site", siteHeader)
            .header("Referer", "https://www.iwara.tv/")
            .header("User-Agent", MediaRepository.DESKTOP_UA)
            .build()
        return executeRequest(req)
    }

    private suspend fun executeRequest(request: Request): String {
        return try {
            val transport = client().newBuilder().followRedirects(false).retryOnConnectionFailure(false).build()
            val text = transport.newCall(request).readResponse { response ->
                val body = response.body
                if (response.code == 403 || response.code == 429 || response.isRedirect ||
                    response.header("cf-mitigated") == "challenge"
                ) {
                    blockedUntil = now() + 15 * 60_000
                    throw IOException("Iwara 限流或需要验证，已暂停请求")
                }
                if (!response.isSuccessful || body == null) throw IOException("Iwara 返回 HTTP ${response.code}")
                if (body.source().request(2_097_153)) throw IOException("Iwara 响应超出大小限制")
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
