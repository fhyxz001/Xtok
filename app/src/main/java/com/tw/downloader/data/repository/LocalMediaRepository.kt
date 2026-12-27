package com.tw.downloader.data.repository

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import com.tw.downloader.data.local.HistoryDbHelper
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Local video scanner & cover manager mirroring reference project app/poster.py.
 * Reads videos from MediaStore (Movies/TwDownloader) and enriches with SQLite metadata.
 */
class LocalMediaRepository(
    context: Context,
    private val historyDb: HistoryDbHelper,
) {
    private val appContext = context.applicationContext
    private val coversDir: File = File(appContext.filesDir, "covers").apply { mkdirs() }

    suspend fun listLocalVideos(): List<LocalMediaItem> = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val recordsMap = historyDb.getAllDownloadedRecordsMap()
        val (follows, blocks) = historyDb.getAuthorSets()
        val byFilePath = recordsMap.values
            .filter { it.filePath.isNotBlank() }
            .associateBy { it.filePath }

        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DURATION,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Video.Media.RELATIVE_PATH)
        } else {
            @Suppress("DEPRECATION")
            projection.add(MediaStore.Video.Media.DATA)
        }

        val selection: String
        val selectionArgs: Array<String>
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            selectionArgs = arrayOf("%TwDownloader%")
        } else {
            @Suppress("DEPRECATION")
            selection = "${MediaStore.Video.Media.DATA} LIKE ?"
            selectionArgs = arrayOf("%TwDownloader%")
        }

        val items = mutableListOf<LocalMediaItem>()
        try {
            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection.toTypedArray(),
                selection,
                selectionArgs,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

                while (cursor.moveToNext()) {
                    val mediaId = cursor.getLong(idCol)
                    val displayName = cursor.getString(nameCol).orEmpty()
                    val sizeBytes = cursor.getLong(sizeCol)
                    val dateModSec = cursor.getLong(modCol)
                    val durationMs = cursor.getLong(durCol)
                    val uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        mediaId,
                    )
                    val uriStr = uri.toString()
                    val stem = displayName.substringBeforeLast('.')

                    val meta = byFilePath[uriStr] ?: recordsMap[stem]
                    val videoId = meta?.id?.ifEmpty { stem } ?: stem
                    val coverFile = findCoverFile(videoId, stem)

                    val handle = meta?.tweetAccount.orEmpty()
                    val normHandle = historyDb.normalizeHandle(handle)
                    val rel = when {
                        normHandle in follows -> AuthorRelation.FOLLOW
                        normHandle in blocks -> AuthorRelation.BLOCK
                        else -> AuthorRelation.NONE
                    }

                    val durationSec = meta?.duration?.takeIf { it > 0L }
                        ?: if (durationMs > 0L) (durationMs / 1000L).coerceAtLeast(1L) else null

                    items.add(
                        LocalMediaItem(
                            id = videoId,
                            uri = uriStr,
                            displayName = displayName,
                            title = meta?.title?.takeIf { it.isNotBlank() } ?: displayName,
                            sizeBytes = sizeBytes,
                            dateModifiedSec = dateModSec,
                            durationSec = durationSec,
                            coverPath = coverFile?.absolutePath,
                            coverVersion = coverFile?.lastModified() ?: 0L,
                            remoteThumbnail = meta?.thumbnail.orEmpty(),
                            tweetUrl = meta?.tweetUrl.orEmpty(),
                            tweetAccount = handle,
                            authorUrl = meta?.authorUrl.orEmpty().ifEmpty {
                                if (handle.isNotEmpty()) "https://x.com/$handle" else ""
                            },
                            urlCd = meta?.urlCd.orEmpty(),
                            postedAt = meta?.postedAt.orEmpty(),
                            authorRelation = rel,
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Permission denied or MediaStore unavailable — return empty list gracefully
        }
        items
    }

    private fun findCoverFile(videoId: String, stem: String): File? {
        val candidates = listOf(videoId, stem)
            .map { FormatUtils.sanitizeFileName(it) }
            .distinct()
            .map { File(coversDir, "$it.jpg") }
        return candidates.firstOrNull { it.exists() && it.length() > 0L }
    }

    /**
     * Load or generate a thumbnail file for a local video URI (API 26+).
     */
    suspend fun ensureVideoThumbnail(item: LocalMediaItem): String? = withContext(Dispatchers.IO) {
        val safeKey = FormatUtils.sanitizeFileName(item.id)
        val coverFile = File(coversDir, "$safeKey.jpg")
        if (coverFile.exists() && coverFile.length() > 0L) {
            return@withContext coverFile.absolutePath
        }
        val thumbCacheDir = File(appContext.cacheDir, "local_thumbs").apply { mkdirs() }
        val thumbFile = File(thumbCacheDir, "$safeKey.jpg")
        if (thumbFile.exists() && thumbFile.length() > 0L) {
            return@withContext thumbFile.absolutePath
        }

        val uri = Uri.parse(item.uri)
        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appContext.contentResolver.loadThumbnail(uri, Size(480, 480), null)
            } else {
                extractFrameBitmap(uri, 1_000_000L)
            }
        } catch (_: Exception) {
            extractFrameBitmap(uri, 0L)
        } ?: return@withContext null

        return@withContext try {
            saveResizedJpeg(bmp, thumbFile, maxEdge = 640, quality = 82)
            bmp.recycle()
            thumbFile.absolutePath
        } catch (_: Exception) {
            bmp.recycle()
            null
        }
    }

    suspend fun replaceCoverFromUri(videoId: String, sourceUri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val safeKey = FormatUtils.sanitizeFileName(videoId)
            val target = File(coversDir, "$safeKey.jpg")
            try {
                val bmp = appContext.contentResolver.openInputStream(sourceUri)?.use { input ->
                    BitmapFactory.decodeStream(input)
                } ?: return@withContext false
                saveResizedJpeg(bmp, target, maxEdge = 960, quality = 88)
                bmp.recycle()
                true
            } catch (_: Exception) {
                false
            }
        }

    suspend fun captureCoverFromVideo(videoId: String, videoUriStr: String, positionMs: Long): Boolean =
        withContext(Dispatchers.IO) {
            val safeKey = FormatUtils.sanitizeFileName(videoId)
            val target = File(coversDir, "$safeKey.jpg")
            val bmp = extractFrameBitmap(Uri.parse(videoUriStr), positionMs.coerceAtLeast(0L) * 1000L)
                ?: return@withContext false
            return@withContext try {
                saveResizedJpeg(bmp, target, maxEdge = 960, quality = 90)
                bmp.recycle()
                true
            } catch (_: Exception) {
                bmp.recycle()
                false
            }
        }

    private fun extractFrameBitmap(uri: Uri, timeUs: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun saveResizedJpeg(src: Bitmap, target: File, maxEdge: Int, quality: Int) {
        val maxDim = maxOf(src.width, src.height)
        val scaled = if (maxDim > maxEdge) {
            val ratio = maxEdge.toFloat() / maxDim.toFloat()
            Bitmap.createScaledBitmap(
                src,
                (src.width * ratio).toInt().coerceAtLeast(1),
                (src.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            src
        }
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.outputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
        if (scaled !== src) scaled.recycle()
        if (target.exists()) target.delete()
        tmp.renameTo(target)
    }

    /**
     * Delete a local video and record its status as `deleted` in SQLite so the remote feed
     * displays `曾删除` and avoids accidental duplicate downloads.
     *
     * Returns [DeleteOutcome].
     */
    suspend fun deleteLocalVideo(item: LocalMediaItem): DeleteOutcome = withContext(Dispatchers.IO) {
        val uri = Uri.parse(item.uri)
        try {
            val deleted = appContext.contentResolver.delete(uri, null, null)
            if (deleted > 0) {
                cleanupAfterDelete(item)
                DeleteOutcome.Success
            } else {
                DeleteOutcome.Failed("未能删除文件")
            }
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e is RecoverableSecurityException) {
                DeleteOutcome.NeedPermission(e.userAction.actionIntent.intentSender)
            } else {
                DeleteOutcome.Failed(e.message ?: "没有删除权限")
            }
        } catch (e: Exception) {
            DeleteOutcome.Failed(e.message ?: "删除失败")
        }
    }

    fun cleanupAfterDelete(item: LocalMediaItem) {
        val safeKey = FormatUtils.sanitizeFileName(item.id)
        File(coversDir, "$safeKey.jpg").delete()
        File(File(appContext.cacheDir, "local_thumbs"), "$safeKey.jpg").delete()
        historyDb.recordVideoStatus(
            videoId = item.id,
            status = VideoStatus.DELETED,
            title = item.title,
            thumbnail = item.remoteThumbnail,
            tweetUrl = item.tweetUrl,
            tweetAccount = item.tweetAccount,
            authorUrl = item.authorUrl,
            urlCd = item.urlCd,
            duration = item.durationSec,
            postedAt = item.postedAt,
        )
    }

    sealed class DeleteOutcome {
        data object Success : DeleteOutcome()
        data class NeedPermission(val intentSender: IntentSender) : DeleteOutcome()
        data class Failed(val error: String) : DeleteOutcome()
    }
}
