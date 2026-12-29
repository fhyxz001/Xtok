package com.tw.downloader

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.request.CachePolicy
import com.tw.downloader.data.repository.MediaRepository
import com.tw.downloader.data.repository.FeedIndex
import com.tw.downloader.data.repository.LibraryStore
import com.tw.downloader.data.repository.MediaFolders
import com.tw.downloader.data.local.LikeStore
import com.tw.downloader.data.local.PlaybackStore
import com.tw.downloader.data.model.ProxyConfig
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

class TwApp : Application(), ImageLoaderFactory {
    internal val personal by lazy { PersonalSettings(this) }
    internal val archive by lazy { com.tw.downloader.data.nas.NasArchive(this) }
    internal val recommendations by lazy { com.tw.downloader.data.repository.Recommendations(this) { playbackStore.history.incognito } }
    internal val library by lazy { LibraryStore(this) { video, added -> recommendations.signal(video, if (added) 8 else -8) } }
    internal val catalog by lazy { FeedIndex(this) }
    internal val repo by lazy { MediaRepository(this) }
    internal val folders by lazy { MediaFolders(this) }
    internal val downloadCenter by lazy { DownloadCenter(this) }
    internal val playbackStore by lazy { PlaybackStore(this) }
    internal val likeStore by lazy { LikeStore(this) }

    private val json = Json { ignoreUnknownKeys = true }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val channel = NotificationChannel(
            CHANNEL_DOWNLOAD,
            "下载",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "下载进度通知"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    override fun newImageLoader(): ImageLoader {
        val appContext = this

        val proxySelector = object : ProxySelector() {
            private var cachedRaw: String? = null
            private var cachedProxies: List<Proxy> = listOf(Proxy.NO_PROXY)

            override fun select(uri: URI?): List<Proxy> {
                val prefs = appContext.getSharedPreferences("tw_downloader", MODE_PRIVATE)
                val raw = prefs.getString("proxy_config", null).orEmpty()
                if (raw == cachedRaw) return cachedProxies
                val result = runCatching {
                    val config = json.decodeFromString<ProxyConfig>(raw.ifEmpty { "{}" })
                    if (!config.enabled || config.selectedId.isEmpty()) {
                        listOf(Proxy.NO_PROXY)
                    } else {
                        val scheme = config.schemes.find { it.id == config.selectedId }
                        if (scheme == null) listOf(Proxy.NO_PROXY)
                        else listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress(scheme.host, scheme.port)))
                    }
                }.getOrDefault(listOf(Proxy.NO_PROXY))
                cachedRaw = raw
                cachedProxies = result
                return result
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {}
        }

        val okHttpClient = OkHttpClient.Builder()
            .proxySelector(proxySelector)
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                val referer = com.tw.downloader.data.repository.FikFapMediaHeaders.refererFor(req.url.host)
                val next = if (referer != null && req.header("Referer") == null) {
                    req.newBuilder().header("Referer", referer).build()
                } else req
                chain.proceed(next)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(okHttpClient)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizePercent(0.06)
                    .build()
            }
            .crossfade(false)
            .build()
    }

    companion object {
        const val CHANNEL_DOWNLOAD = "downloads"
        const val NOTIFICATION_DOWNLOAD_BATCH = 1001
        const val NOTIFICATION_DOWNLOAD_SINGLE = 1002
    }
}
