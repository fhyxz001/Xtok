package com.tw.downloader.data.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.StatFs
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.repository.MediaRepository
import kotlinx.coroutines.*
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

@UnstableApi
object VideoCacheManager {
    @Volatile private var instance: SimpleCache? = null
    @Volatile private var prefetchClient: OkHttpClient? = null

    fun getCache(context: Context): SimpleCache {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: SimpleCache(
                File(context.applicationContext.cacheDir, "video_cache"),
                LeastRecentlyUsedCacheEvictor(PrefetchPlan.cacheLimit(StatFs(context.cacheDir.path).availableBytes)),
                StandaloneDatabaseProvider(context.applicationContext),
            ).also { instance = it }
        }
    }

    fun playbackFactory(
        context: Context, client: OkHttpClient, privateMode: Boolean, onCacheRead: (() -> Unit)? = null,
    ): DataSource.Factory {
        val upstream = OkHttpDataSource.Factory(client).setUserAgent(MediaRepository.DESKTOP_UA)
        if (privateMode) return upstream
        return CacheDataSource.Factory()
            .setCache(getCache(context))
            .apply {
                if (onCacheRead != null) setCacheReadDataSourceFactory(DataSource.Factory {
                    FileDataSource().apply {
                        addTransferListener(object : TransferListener {
                            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
                            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                                if (bytesTransferred > 0) onCacheRead()
                            }
                        })
                    }
                })
            }
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private fun plan(context: Context, wifiOnly: Boolean, nas: Boolean): PrefetchPlan {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return PrefetchPlan.OFF
        val battery = context.getSystemService(BatteryManager::class.java)
        return PrefetchPlan.choose(
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            metered = cm.isActiveNetworkMetered,
            downKbps = caps.linkDownstreamBandwidthKbps,
            restricted = cm.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED,
            lowPower = context.getSystemService(PowerManager::class.java).isPowerSaveMode ||
                (!battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0..20),
            wifiOnly = wifiOnly, nas = nas, freeBytes = StatFs(context.cacheDir.path).availableBytes,
        )
    }

    // Never cancel the foreground player's dispatcher or compete for its connection pool.
    private fun isolated(client: OkHttpClient): OkHttpClient {
        prefetchClient?.takeIf { it.proxySelector == client.proxySelector }?.let { return it }
        return client.newBuilder()
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .dispatcher(Dispatcher())
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS)
            .build().also { prefetchClient = it }
    }

    suspend fun prefetchHeads(
        context: Context, client: OkHttpClient, videos: List<VideoEntry>, wifiOnly: Boolean,
        nasFactory: DataSource.Factory?,
    ) = withContext(Dispatchers.IO) {
        val nas = nasFactory != null
        val policy = plan(context, wifiOnly, nas)
        if (policy == PrefetchPlan.OFF) return@withContext
        val targets = videos.filter { !it.isLocal && it.isNas == nas && (nas || it.src.startsWith("http")) }
            .distinctBy { it.src }.take(policy.count)
        val cache = getCache(context)
        val factory = nasFactory ?: playbackFactory(context, isolated(client), false)
        // At most two simultaneous readers, even on a fast network. NAS uses its own authenticated factory.
        targets.chunked(2).forEach { batch ->
            if (policy != plan(context, wifiOnly, nas)) return@withContext
            batch.map { video ->
                async {
                    val key = if (nas) video.id else video.src
                    if (cache.isCached(key, 0, policy.bytes)) return@async
                    val spec = DataSpec.Builder().setUri(video.src).setKey(key).setLength(policy.bytes).build()
                    val source = factory.createDataSource()
                    try {
                        val job = coroutineContext.job
                        runInterruptible {
                            source.open(spec)
                            val buffer = ByteArray(64 * 1024)
                            var left = policy.bytes
                            while (left > 0) {
                                job.ensureActive()
                                val read = source.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                                if (read == C.RESULT_END_OF_INPUT) break
                                left -= read
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Best effort; the foreground player retries on demand.
                    } finally {
                        runCatching { source.close() }
                    }
                }
            }.awaitAll()
        }
    }

    fun clearCache(context: Context) {
        val cache = getCache(context)
        cache.keys.toList().forEach { cache.removeResource(it) }
    }
}
