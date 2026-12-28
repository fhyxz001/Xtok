package com.tw.downloader.data.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.tw.downloader.data.download.MultiThreadDownloader.DownloadProgress
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.data.repository.DEFAULT_FOLDER
import com.tw.downloader.data.repository.MediaRepository
import com.tw.downloader.utils.FormatUtils
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Keep resumable parts out of the cache. On publish failure remove only the row/document we just created. */
internal class DownloadStore(
    private val context: Context, private val repo: MediaRepository,
    private val onPublished: (DownloadTask, Uri) -> Unit = { _, _ -> },
) {
    private val parts = context.noBackupFilesDir.resolve("transfers")

    suspend fun discard(task: DownloadTask) = withContext(Dispatchers.IO) {
        for (suffix in listOf(".part", ".ranges", ".ranges.tmp")) parts.resolve(task.token + suffix).delete()
    }

    suspend fun saveVideo(task: DownloadTask, report: suspend (DownloadProgress) -> Unit) = withContext(Dispatchers.IO) {
        val item = task.item
        // A crash between committing history and removing the task must not publish a second copy.
        if (repo.historyDb.downloadedPath(item.id, item.urlCd) != null) return@withContext
        val temp = parts.resolve(task.token + ".part")
        val extension = item.url.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase()
            .takeIf { it in setOf("mp4", "mov", "webm", "mkv", "m4v") } ?: "mp4"
        val mime = when (extension) {
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> "video/mp4"
        }
        val name = "${FormatUtils.sanitizeFileName(item.id)}.$extension"
        MultiThreadDownloader.downloadToFile(repo.getDownloadClient(), item.url, temp,
            checkpoint = parts.resolve(task.token + ".ranges"),
            reserveSpace = { remaining ->
                check(StatFs(parts.path).availableBytes > remaining.coerceAtLeast(0L)) { "剩余存储空间不足" }
            },
        ) { report(it.copy(percent = it.percent.coerceAtMost(99))) }
        if (task.folder.isEmpty()) {
            val destination = context.getExternalFilesDir(null) ?: parts
            check(StatFs(destination.path).availableBytes >= temp.length()) { "保存目录空间不足" }
        }
        val published = publish(temp, name, mime, DEFAULT_FOLDER, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, task.folder) { uri ->
            repo.historyDb.recordVideoStatus(
                videoId = item.id, status = VideoStatus.DOWNLOADED, title = item.title,
                thumbnail = item.thumbnail, url = item.url, tweetUrl = item.tweetUrl,
                tweetAccount = item.tweetAccount, authorUrl = item.authorUrl, urlCd = item.urlCd,
                filePath = uri.toString(), duration = item.duration, pv = item.pv,
                favorite = item.favorite, postedAt = item.postedAt,
            )
        }
        withContext(Dispatchers.Main.immediate + kotlinx.coroutines.NonCancellable) {
            onPublished(task, published)
        }
    }

    suspend fun saveUpdate(url: String, version: String, report: suspend (DownloadProgress) -> Unit): String {
        val name = "X下载器-${FormatUtils.sanitizeFileName(version)}.apk"
        download(url, report, suffix = ".apk") { temp ->
            val apk = context.packageManager.getPackageArchiveInfo(temp.absolutePath, 0)
            check(apk?.packageName == context.packageName) { "更新包损坏或与当前应用不匹配" }
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            publish(temp, name, "application/vnd.android.package-archive", Environment.DIRECTORY_DOWNLOADS, collection)
        }
        return name
    }

    private suspend fun download(
        url: String,
        report: suspend (DownloadProgress) -> Unit,
        suffix: String = ".part",
        commit: suspend (File) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val temp = File.createTempFile("transfer-", suffix, dir)
        try {
            MultiThreadDownloader.downloadToFile(repo.getDownloadClient(), url, temp) {
                report(if (it.percent == 100) it.copy(percent = 99) else it)
            }
            commit(temp)
        } finally {
            temp.delete()
        }
    }

    suspend fun publishNas(temp: File, name: String, folder: String) {
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase())
            ?: "video/mp4"
        publish(temp, name, mime, DEFAULT_FOLDER, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, folder)
    }

    private suspend fun publish(
        temp: File,
        name: String,
        mime: String,
        directory: String,
        collection: Uri,
        folder: String = "",
        record: (Uri) -> Unit = {},
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            if (folder.isNotEmpty()) return@apply
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val folder = File(Environment.getExternalStorageDirectory(), directory)
                check(folder.isDirectory || folder.mkdirs()) { "无法创建下载目录" }
                val dest = File(folder, name)
                check(!dest.exists()) { "同名文件已存在" }
                @Suppress("DEPRECATION")
                put(MediaStore.MediaColumns.DATA, dest.absolutePath)
            }
        }
        coroutineContext.ensureActive()
        val uri = if (folder.isEmpty()) {
            checkNotNull(resolver.insert(collection, values)) { "创建文件失败" }
        } else {
            val tree = Uri.parse(folder)
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            checkNotNull(DocumentsContract.createDocument(resolver, parent, mime, name)) { "无法写入所选文件夹" }
        }
        try {
            checkNotNull(resolver.openOutputStream(uri)) { "无法打开输出流" }.use { output ->
                temp.inputStream().use { input ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            coroutineContext.ensureActive()
            if (folder.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, ready, null, null) == 1) { "未能保存文件" }
            }
            record(uri)
            return uri
        } catch (failure: Exception) {
            runCatching {
                if (folder.isEmpty()) resolver.delete(uri, null, null) else DocumentsContract.deleteDocument(resolver, uri)
            }.onFailure(failure::addSuppressed)
            throw failure
        }
    }
}
