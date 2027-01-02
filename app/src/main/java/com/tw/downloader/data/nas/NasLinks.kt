package com.tw.downloader.data.nas

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal val mediaKeyPattern = Regex("[A-Za-z0-9_-]{8,64}")
private val mediaPath = Regex("/api/xtok/library/([A-Za-z0-9_-]{8,64})(/cover)?")

/**
 * Library videos are saved under a permanent address that carries the media key but no signature.
 * It survives an IP change and a six hour old history entry; the real link is looked up when it is opened.
 */
internal fun mediaAddress(base: HttpUrl, key: String, cover: Boolean = false): String =
    base.newBuilder().addPathSegments("api/xtok/library").addPathSegment(key)
        .apply { if (cover) addPathSegment("cover") }.build().toString()

internal fun mediaKey(url: HttpUrl): String? = mediaPath.matchEntire(url.encodedPath)?.groupValues?.get(1)
internal fun isCoverAddress(url: HttpUrl): Boolean = mediaPath.matches(url.encodedPath) && url.encodedPath.endsWith("/cover")

/** Signed links stay in memory only and are renewed shortly before they expire. Blocking: call from a worker. */
internal class NasLinks(
    private val api: NasApi,
    private val session: () -> NasEndpoint,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Link(val url: HttpUrl, val expires: Long)
    private val streams = ConcurrentHashMap<String, Link>()
    private val covers = ConcurrentHashMap<String, Link>()
    private val relays = ConcurrentHashMap<String, Link>()

    fun clear() { listOf(streams, covers, relays).forEach { it.clear() } }
    fun forget(key: String) { streams.remove(key); covers.remove(key) }

    private fun MutableMap<String, Link>.keep(key: String, url: HttpUrl?) {
        if (url == null) return
        if (size > 2_000) this.clear()
        val expires = url.queryParameter("exp")?.toLongOrNull()?.times(1000) ?: (now() + 30 * 60_000L)
        put(key, Link(url, expires - 5 * 60_000L))
    }

    private fun Map<String, Link>.valid(key: String): HttpUrl? = get(key)?.takeIf { it.expires > now() }?.url

    fun remember(base: HttpUrl, item: NasMediaItem) {
        streams.keep(item.key, base.signed(item.streamUrl))
        covers.keep(item.key, base.signed(item.coverUrl))
    }

    fun rememberRelay(base: HttpUrl, address: String, path: String?) { relays.keep(address, base.signed(path)) }

    private fun renew(key: String) {
        val nas = session()
        remember(nas.base, api.mediaBlocking(nas, key))
    }

    fun knownStream(key: String): HttpUrl? = streams.valid(key)

    fun stream(key: String, fresh: Boolean = false): HttpUrl {
        if (!fresh) streams.valid(key)?.let { return it }
        renew(key)
        return streams[key]?.url ?: throw NasApiException("NAS 上的文件已移除", 404)
    }

    private fun cover(key: String, fresh: Boolean): HttpUrl {
        if (!fresh) covers.valid(key)?.let { return it }
        renew(key)
        return covers[key]?.url ?: throw IOException("No cover")
    }

    fun knownRelay(address: String): HttpUrl? = relays.valid(address)

    /** Null when the NAS refuses to relay this address. */
    fun relay(address: String): HttpUrl? {
        knownRelay(address)?.let { return it }
        val nas = session()
        val path = api.signBlocking(nas, listOf(address))[address] ?: return null
        rememberRelay(nas.base, address, path)
        return relays[address]?.url
    }

    /** Opens the real file behind a permanent address, with one new signature if the old one was rejected. */
    fun open(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val key = mediaKey(request.url) ?: throw IOException("Unexpected NAS media address")
        val poster = isCoverAddress(request.url)
        fun attempt(fresh: Boolean) = chain.proceed(request.newBuilder()
            .url(if (poster) cover(key, fresh) else stream(key, fresh)).removeHeader("Authorization").build())
        val response = attempt(false)
        if (response.code != 403) return response
        response.close()
        return attempt(true)
    }
}
