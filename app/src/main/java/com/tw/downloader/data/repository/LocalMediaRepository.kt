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
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Size
import com.tw.downloader.TwApp
import com.tw.downloader.data.local.HistoryDbHelper
import com.tw.downloader.data.model.AuthorRelation
import com.tw.downloader.data.model.LocalMediaItem
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.utils.FormatUtils
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Read the default MediaStore folder and explicitly authorized document trees.
 * Only a matching download URI (or a legacy default-folder record) links a file to an online ID.
 */
class LocalMediaRepository(
    context: Context,
    private val historyDb: HistoryDbHelper,
) {
    private val appContext = context.applicationContext
    private val coversDir: File = File(appContext.filesDir, "covers").apply { mkdirs() }

    internal suspend fun downloadedSource(id: String, alias: String): String? = withContext(Dispatchers.IO) {
        if (id.isBlank()) return@withContext null
        try {
            val path = historyDb.downloadedPath(id, alias) ?: return@withContext null
            val uri = if (path.startsWith('/')) Uri.fromFile(File(path)) else Uri.parse(path)
            if (uri.scheme != "content" && uri.scheme != "file") return@withContext null
            appContext.contentResolver.openFileDescriptor(uri, "r")?.use {
                if (it.statSize == 0L) null else uri.toString()
            }
        } catch (_: Exception) {
            // An external delete or a revoked MediaStore grant must not break online playback.
            null
        }
    }

    internal data class Scan(val videos: List<LocalMediaItem>, val unavailable: Set<String>)

    internal suspend fun listLocalVideos(): Scan = withContext(Dispatchers.IO) {
        val folders = (appContext as TwApp).folders
        val trees = folders.trees
        val unavailable = mutableSetOf<String>()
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
            selection = "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
            selectionArgs = arrayOf("$DEFAULT_FOLDER/")
        } else {
            @Suppress("DEPRECATION")
            selection = "${MediaStore.Video.Media.DATA} LIKE ? AND ${MediaStore.Video.Media.DATA} NOT LIKE ?"
            selectionArgs = arrayOf("%/$DEFAULT_FOLDER/%", "%/$DEFAULT_FOLDER/%/%")
        }

        val items = mutableListOf<LocalMediaItem>()
        fun appendVideo(uriStr: String, displayName: String, sizeBytes: Long, dateModSec: Long,
                        durationMs: Long, folder: String) {
            val stem = displayName.substringBeforeLast('.')

            val meta = byFilePath[uriStr] ?: recordsMap[stem]?.takeIf {
                folder.isEmpty() && (it.filePath.isBlank() || it.filePath.startsWith('/'))
            }
            val videoId = meta?.id ?: if (folder.isEmpty()) stem else "file-" + UUID.nameUUIDFromBytes(uriStr.toByteArray())
            val coverFile = findCoverFile(videoId, if (folder.isEmpty()) stem else videoId)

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
                    hasDownloadRecord = meta != null,
                    folder = folder,
                )
            )
        }
        try {
            checkNotNull(resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection.toTypedArray(),
                selection,
                selectionArgs,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC",
            )) { "无法读取系统媒体库" }.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

                while (cursor.moveToNext()) {
                    ensureActive()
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
                    appendVideo(uriStr, displayName, sizeBytes, dateModSec, durationMs, "")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (trees.isEmpty() && e !is SecurityException) throw e
            unavailable += ""
        }
        for (key in trees) {
            try {
                for (file in folders.files(key)) appendVideo(file.uri, file.name, file.size, file.modified, 0, key)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unavailable += key
            }
        }
        Scan(items.distinctBy { it.uri }, unavailable)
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
            thumbFile.absolutePath
        } catch (_: Exception) {
            null
        } finally {
            bmp.recycle()
        }
    }

    suspend fun replaceCoverFromUri(videoId: String, sourceUri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val safeKey = FormatUtils.sanitizeFileName(videoId)
            val target = File(coversDir, "$safeKey.jpg")
            try {
                val resolver = appContext.contentResolver
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, options) }
                val edge = maxOf(options.outWidth, options.outHeight)
                if (edge <= 0) return@withContext false
                options.inJustDecodeBounds = false
                options.inSampleSize = 1
                while (edge / options.inSampleSize >= 2 * 960) options.inSampleSize *= 2
                val bmp = resolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    ?: return@withContext false
                try {
                    saveResizedJpeg(bmp, target, maxEdge = 960, quality = 88)
                    true
                } finally {
                    bmp.recycle()
                }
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
                true
            } catch (_: Exception) {
                false
            } finally {
                bmp.recycle()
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
        try {
            target.replaceAtomically { out ->
                check(scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "无法编码封面" }
            }
        } finally {
            if (scaled !== src) scaled.recycle()
        }
    }

    /**
     * Delete a local video and record its status as `deleted` in SQLite so the remote feed
     * displays `曾删除` and avoids accidental duplicate downloads.
     *
     * Returns [DeleteOutcome].
     */
    suspend fun deleteLocalVideo(item: LocalMediaItem): DeleteOutcome<IntentSender> = withContext(Dispatchers.IO) {
        val uri = Uri.parse(item.uri)
        try {
            val deleted = if (item.folder.isNotEmpty()) DocumentsContract.deleteDocument(appContext.contentResolver, uri)
                else appContext.contentResolver.delete(uri, null, null) > 0
            if (deleted) {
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

    private fun cleanupAfterDelete(item: LocalMediaItem) {
        val safeKey = FormatUtils.sanitizeFileName(item.id)
        File(coversDir, "$safeKey.jpg").delete()
        File(File(appContext.cacheDir, "local_thumbs"), "$safeKey.jpg").delete()
        if (!item.hasDownloadRecord) return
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
}

/** Never remove an existing cover before a complete replacement is available. */
internal fun File.replaceAtomically(write: (OutputStream) -> Unit) {
    val temp = File.createTempFile("cover-", ".tmp", parentFile)
    try {
        temp.outputStream().use(write)
        check(temp.length() > 0L) { "封面为空" }
        Files.move(temp.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temp.delete()
    }
}
