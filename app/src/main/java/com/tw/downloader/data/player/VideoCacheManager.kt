package com.tw.downloader.data.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/**
 * Disk cache for video heads & playback data so swiping to a pre-fetched video starts instantly.
 */
@UnstableApi
object VideoCacheManager {

    private const val CACHE_MAX_BYTES = 1024L * 1024 * 1024 // 1GB LRU (single clips can be 50-180MB)
    private const val PREFETCH_HEAD_BYTES = 3L * 1024 * 1024 // moov (~1MB) + initial mdat
    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"

    @Volatile
    private var instance: SimpleCache? = null

    @Volatile
    private var prefetchClient: OkHttpClient? = null

    fun getCache(context: Context): SimpleCache {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: SimpleCache(
                File(context.applicationContext.cacheDir, "video_cache"),
                LeastRecentlyUsedCacheEvictor(CACHE_MAX_BYTES),
                StandaloneDatabaseProvider(context.applicationContext),
            ).also { instance = it }
        }
    }

    fun createCacheDataSourceFactory(
        context: Context,
        playbackClient: OkHttpClient,
    ): CacheDataSource.Factory {
        val upstream = OkHttpDataSource.Factory(playbackClient).setUserAgent(DESKTOP_UA)
        return CacheDataSource.Factory()
            .setCache(getCache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Prefetch first few MB of the given video URLs concurrently.
     * Uses an isolated connection pool + dispatcher so prefetch never starves active playback.
     */
    suspend fun prefetchHeads(
        context: Context,
        playbackClient: OkHttpClient,
        urls: List<String>,
    ) = withContext(Dispatchers.IO) {
        val targets = urls.filter { it.startsWith("http") }.distinct().take(3)
        if (targets.isEmpty()) return@withContext

        val base = prefetchClient
        val client = if (base != null && base.proxy == playbackClient.proxy) {
            base
        } else {
            playbackClient.newBuilder()
                .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
                .dispatcher(Dispatcher().apply {
                    maxRequests = 3
                    maxRequestsPerHost = 3
                })
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
                .also { prefetchClient = it }
        }

        val cache = getCache(context)
        val factory = createCacheDataSourceFactory(context, client)

        coroutineScope {
            targets.map { url ->
                async {
                    // Skip URLs whose first 2.5MB are already contiguous in cache.
                    if (cache.getCachedBytes(url, 0, PREFETCH_HEAD_BYTES - 512 * 1024) >=
                        PREFETCH_HEAD_BYTES - 512 * 1024
                    ) return@async

                    val spec = DataSpec.Builder()
                        .setUri(url)
                        .setPosition(0)
                        .setLength(PREFETCH_HEAD_BYTES)
                        .build()
                    val dataSource = factory.createDataSource()
                    try {
                        var opened = false
                        try {
                            dataSource.open(spec)
                            opened = true
                            val buffer = ByteArray(64 * 1024)
                            var remaining = PREFETCH_HEAD_BYTES
                            while (remaining > 0) {
                                coroutineContext.ensureActive()
                                val n = dataSource.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                if (n == C.RESULT_END_OF_INPUT) break
                                remaining -= n
                            }
                        } finally {
                            if (opened) try { dataSource.close() } catch (_: Exception) {}
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Best-effort prefetch; failures are ignored, playback fetches on demand.
                    }
                }
            }.awaitAll()
        }
    }

    fun clearCache(context: Context) {
        try {
            val cache = getCache(context)
            cache.keys.toList().forEach { cache.removeResource(it) }
        } catch (_: Exception) {
        }
    }
}
