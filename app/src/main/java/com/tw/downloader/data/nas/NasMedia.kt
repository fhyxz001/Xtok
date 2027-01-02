package com.tw.downloader.data.nas

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.model.nasVideo
import com.tw.downloader.data.model.videoIdPattern
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * What the NAS can do for an online video: play the copy it already has, or fetch the video through its
 * own proxy. Both are shortcuts. Any failure returns to the original address and pauses the shortcut.
 */
internal class NasMedia(
    private val client: NasDownloadClient,
    private val network: () -> Reach,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    /** [lan]: a home NAS can be reached. [proxied]: the phone already has its own way to the sources. */
    data class Reach(val lan: Boolean, val proxied: Boolean)

    /** Video ID to media key, for the videos that were looked up. */
    var existing by mutableStateOf(emptyMap<String, String>())
        private set
    private val checked = HashMap<String, Long>()
    private var version = -1
    @Volatile private var pausedUntil = 0L
    @Volatile private var lastReach = Reach(lan = false, proxied = false)
    @Volatile private var reachAt = Long.MIN_VALUE

    private fun reach(): Reach {
        val now = clock()
        if (reachAt == Long.MIN_VALUE || now - reachAt > 3_000) {
            // A trusted HTTPS address outside the home network works from anywhere.
            val remote = nasServiceAddress(client.address)?.let { !isLanHost(it.host) } == true
            lastReach = network().let { if (remote) it.copy(lan = true) else it }
            reachAt = now
        }
        return lastReach
    }

    private fun available() = client.connected && !client.rejected && clock() >= pausedUntil && reach().lan
    fun report(error: Throwable) {
        // An answer from the NAS, even a refusal, means it is there. Only an unreachable one is left alone for a while.
        if (error is IOException && error !is NasApiException) pausedUntil = clock() + 60_000
    }
    fun resume() { pausedUntil = 0L; reachAt = Long.MIN_VALUE }

    fun has(videoId: String) = client.connected && videoId in existing

    private fun sync() {
        if (version == client.connectionVersion) return
        version = client.connectionVersion
        existing = emptyMap()
        checked.clear()
    }

    /** Feed order, in batches, and never the same video twice within ten minutes. */
    suspend fun lookUp(ids: List<String>) {
        sync()
        if (!client.has("exists") || !available()) return
        val now = clock()
        val wanted = ids.distinct().filter { id -> videoIdPattern.matches(id) && checked[id]?.let { now - it < 600_000 } != true }
        val started = version
        for (batch in wanted.chunked(200)) {
            val found = try { client.api.exists(client.endpoint(), batch) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                report(e)
                return
            }
            if (started != client.connectionVersion) return
            batch.forEach { checked[it] = now }
            existing = existing - batch.toSet() + found.filterValues(mediaKeyPattern::matches)
        }
    }

    fun saved(videoId: String, key: String?) {
        sync()
        if (key != null && mediaKeyPattern.matches(key)) existing = existing + (videoId to key) else checked.remove(videoId)
    }

    fun removed(key: String) {
        client.links.forget(key)
        val gone = existing.filterValues { it == key }.keys
        existing = existing - gone
        gone.forEach { checked.remove(it) }
    }

    /** Relaying is for phones without a proxy or VPN of their own. */
    fun relaying(): Boolean = client.relayAllowed && client.has("relay") && available() && !reach().proxied

    /** A temporary playback address on the NAS, or null to play the original one. Never delays playback for long. */
    suspend fun source(entry: VideoEntry): String? {
        sync()
        if (entry.isLocal || entry.isNas || !available()) return null
        val key = if (client.preferCopies) existing[entry.id] else null
        if (key == null && !(relaying() && entry.nasVideo() != null)) return null
        var answered = false
        val address = withTimeoutOrNull(2_500) {
            val found = try {
                if (key != null) stream(key) else relay(entry.src)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is NasApiException && e.code == 404 && key != null) removed(key)
                report(e)
                null
            }
            answered = true
            found
        }
        if (!answered) pausedUntil = clock() + 60_000
        return address
    }

    private suspend fun stream(key: String): String? {
        if (client.links.knownStream(key) == null) {
            val nas = client.endpoint()
            client.links.remember(nas.base, client.api.media(nas, key))
        }
        return client.links.knownStream(key)?.toString()
    }

    private suspend fun relay(address: String): String? {
        if (client.links.knownRelay(address) == null) {
            val nas = client.endpoint()
            client.links.rememberRelay(nas.base, address, client.api.sign(nas, listOf(address))[address])
        }
        return client.links.knownRelay(address)?.toString()
    }

    /** The player gave up on an address from [source]: do not try the same way again right away. */
    fun playbackFailed() { pausedUntil = clock() + 60_000 }

    /** For the image loader: library covers always come from the NAS, source covers only while relaying. */
    fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (mediaKey(request.url) != null) return client.links.open(chain)
        if (!relaying() || !relayableCover(request.url.host)) return chain.proceed(request)
        val relay = try { client.links.relay(request.url.toString()) } catch (e: IOException) { report(e); null }
        if (relay == null) return chain.proceed(request)
        val response = try { chain.proceed(request.newBuilder().url(relay).build()) } catch (e: IOException) {
            report(e)
            return chain.proceed(request)
        }
        if (response.isSuccessful) return response
        response.close()
        return chain.proceed(request)
    }
}

private val coverHosts = setOf("pbs.twimg.com", "www.twiidol.com", "pektino.com", "www.pektino.com",
    "twiclip.app", "sfmcompile.club")
private fun relayableCover(host: String) = host in coverHosts

/** Wi-Fi, Ethernet or a VPN can lead home; mobile data alone cannot. */
internal fun readReach(context: Context, appProxy: Boolean): NasMedia.Reach {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return NasMedia.Reach(lan = false, proxied = appProxy)
    val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    return NasMedia.Reach(
        lan = vpn || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
        proxied = appProxy || vpn,
    )
}
