package com.tw.downloader

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.request.CachePolicy
import com.tw.downloader.data.download.NasDownloadClient
import com.tw.downloader.data.nas.LanDirectSelector
import com.tw.downloader.data.nas.NasMedia
import com.tw.downloader.data.nas.NasSync
import com.tw.downloader.data.nas.PairLink
import com.tw.downloader.data.nas.SyncKind
import com.tw.downloader.data.nas.readReach
import com.tw.downloader.data.network.upgradeToTls
import com.tw.downloader.data.repository.MediaRepository
import com.tw.downloader.data.repository.FeedIndex
import com.tw.downloader.data.repository.LibraryStore
import com.tw.downloader.data.repository.MediaFolders
import com.tw.downloader.data.repository.PhoneSyncLibrary
import com.tw.downloader.data.repository.progressData
import com.tw.downloader.data.repository.sharedData
import com.tw.downloader.data.repository.sharedId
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
    internal val library: LibraryStore by lazy {
        LibraryStore(this, onLater = { video, added ->
            val data = video.sharedData()
            val id = video.sharedId()
            if (data != null && id != null) sync.changed(SyncKind.LATER, id, deleted = !added, data = data)
        }) { video, added -> recommendations.signal(video, if (added) 8 else -8) }
    }
    internal val catalog by lazy { FeedIndex(this) }
    internal val repo: MediaRepository by lazy { MediaRepository(this) }
    internal val folders by lazy { MediaFolders(this) }
    internal val downloadCenter by lazy { DownloadCenter(this) }
    internal val playbackStore: PlaybackStore by lazy {
        PlaybackStore(this, onProgress = { record ->
            val id = record.video.sharedId()
            val data = progressData(record)
            if (id != null && data != null) sync.changed(SyncKind.PROGRESS, id, data = data)
        }, onCleared = { records ->
            records.forEach { record -> record.video.sharedId()?.let { id -> sync.changed(SyncKind.PROGRESS, id, deleted = true) } }
        })
    }
    internal val likeStore: LikeStore by lazy { LikeStore(this) }

    // One connection to the NAS for the whole app. Types are explicit because these refer to each other.
    internal val nasDownloads: NasDownloadClient by lazy { NasDownloadClient(this) }
    internal val nasMedia: NasMedia by lazy { NasMedia(nasDownloads, { readReach(this, appProxy() != null) }) }
    internal val sync: NasSync by lazy { NasSync(this, nasDownloads, PhoneSyncLibrary(this), { playbackStore.history.incognito }) }

    /** A pairing link waiting for the user to confirm its address. */
    internal var pairLink by mutableStateOf<PairLink?>(null)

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

    @Volatile private var proxyState: Pair<String, Proxy?> = "" to null

    /** The proxy chosen in settings, parsed again only when it was edited. */
    private fun appProxy(): Proxy? {
        val raw = getSharedPreferences("tw_downloader", MODE_PRIVATE).getString("proxy_config", null).orEmpty()
        proxyState.let { (known, proxy) -> if (known == raw) return proxy }
        val scheme = runCatching { json.decodeFromString<ProxyConfig>(raw.ifEmpty { "{}" }) }.getOrNull()
            ?.takeIf { it.enabled }?.let { config -> config.schemes.find { it.id == config.selectedId } }
        val proxy = scheme?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(it.host, it.port)) }
        proxyState = raw to proxy
        return proxy
    }

    override fun newImageLoader(): ImageLoader {
        val proxySelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = LanDirectSelector(appProxy()).select(uri)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {}
        }

        val okHttpClient = OkHttpClient.Builder()
            .proxySelector(proxySelector)
            .addInterceptor(upgradeToTls)
            .addInterceptor { chain -> nasMedia.intercept(chain) }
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
