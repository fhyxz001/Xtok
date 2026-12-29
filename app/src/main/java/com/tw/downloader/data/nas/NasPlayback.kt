package com.tw.downloader.data.nas

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.tw.downloader.data.player.VideoCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Builds a Media3 DataSource.Factory for a NAS connection, sharing the app's disk video cache.
 */
object NasPlayback {

    @OptIn(UnstableApi::class)
    fun createDataSourceFactory(context: Context, conn: NasConnection, privateMode: Boolean = false): DataSource.Factory {
        val upstream: DataSource.Factory = when (conn.protocol) {
            NasProtocol.WEBDAV -> {
                val client = OpenListAuth.originScopedClient(conn, readTimeoutSec = 30, followRedirects = true)
                OkHttpDataSource.Factory(client).setUserAgent("twAndroid/1.0")
            }

            NasProtocol.OPENLIST -> {
                val client = OpenListAuth.originScopedClient(conn, readTimeoutSec = 30, followRedirects = true)
                OkHttpDataSource.Factory(client).setUserAgent("twAndroid/1.0")
            }

            NasProtocol.SMB -> SmbDataSourceFactory(conn)
        }

        if (privateMode) return upstream
        return CacheDataSource.Factory()
            .setCache(VideoCacheManager.getCache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}

/**
 * Poster/duration loader for NAS videos, cached under cacheDir/nas_thumbs.
 */
object NasThumbnails {

    data class Meta(val posterPath: String?, val durationMs: Long)

    private val semaphore = Semaphore(3)

    suspend fun load(context: Context, conn: NasConnection, entry: NasEntry, local: File? = null): Meta? =
        withContext(Dispatchers.IO) {
            semaphore.withPermit {
                val dir = File(context.cacheDir, "nas_thumbs").apply { mkdirs() }
                val key = sha1(entry.cacheKey(conn))
                val posterFile = File(dir, "$key.jpg")
                val durFile = File(dir, "$key.dur")
                val cachedDuration = runCatching { durFile.readText().trim().toLong() }.getOrDefault(0L)

                if (posterFile.exists() && posterFile.length() > 0 && cachedDuration > 0) {
                    return@withPermit Meta(posterFile.absolutePath, cachedDuration)
                }

                val retriever = MediaMetadataRetriever()
                var smbSource: SmbMediaDataSource? = null
                try {
                    if (local?.isFile == true) retriever.setDataSource(local.absolutePath) else when (conn.protocol) {
                        NasProtocol.WEBDAV -> {
                            val (finalUrl, headers) = OpenListAuth.resolveFinalUrlForRetriever(conn, NasUrls.webdavFileUrl(conn, entry.path))
                            retriever.setDataSource(finalUrl, headers)
                        }

                        NasProtocol.OPENLIST -> {
                            val startUrl = OpenListAuth.resolveDownloadUrlBlocking(conn, entry)
                            val (finalUrl, headers) = OpenListAuth.resolveFinalUrlForRetriever(conn, startUrl)
                            retriever.setDataSource(finalUrl, headers)
                        }

                        NasProtocol.SMB -> {
                            val source = SmbMediaDataSource(conn, entry.path)
                            smbSource = source
                            retriever.setDataSource(source)
                        }
                    }

                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: cachedDuration
                    if (durationMs > 0) runCatching { durFile.writeText(durationMs.toString()) }

                    if (!posterFile.exists() || posterFile.length() == 0L) {
                        val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: retriever.frameAtTime
                        if (frame != null) {
                            runCatching {
                                FileOutputStream(posterFile).use { out ->
                                    frame.compress(Bitmap.CompressFormat.JPEG, 82, out)
                                }
                            }
                            frame.recycle()
                            if (posterFile.exists() && posterFile.length() == 0L) posterFile.delete()
                        }
                    }

                    val poster = if (posterFile.exists() && posterFile.length() > 0) posterFile.absolutePath else null
                    if (poster == null && durationMs <= 0) null else Meta(poster, durationMs)
                } catch (_: Exception) {
                    null
                } finally {
                    runCatching { retriever.release() }
                    runCatching { smbSource?.close() }
                }
            }
        }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
