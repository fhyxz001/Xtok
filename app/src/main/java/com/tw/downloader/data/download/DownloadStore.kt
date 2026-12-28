package com.tw.downloader.data.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.tw.downloader.data.download.MultiThreadDownloader.DownloadProgress
import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoStatus
import com.tw.downloader.data.repository.MediaRepository
import com.tw.downloader.utils.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/** Downloads are private until complete; failed publication rolls back the MediaStore row. */
internal class DownloadStore(private val context: Context, private val repo: MediaRepository) {
    suspend fun saveVideo(item: MediaItem, report: suspend (DownloadProgress) -> Unit) {
        val extension = item.url.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase()
            .takeIf { it in setOf("mp4", "mov", "webm", "mkv", "m4v") } ?: "mp4"
        val mime = when (extension) {
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            else -> "video/mp4"
        }
        val name = "${FormatUtils.sanitizeFileName(item.id)}.$extension"
        download(item.url, report) { temp ->
            publish(temp, name, mime, "${Environment.DIRECTORY_MOVIES}/TwDownloader",
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI) { uri ->
                repo.historyDb.recordVideoStatus(
                    videoId = item.id, status = VideoStatus.DOWNLOADED, title = item.title,
                    thumbnail = item.thumbnail, url = item.url, tweetUrl = item.tweetUrl,
                    tweetAccount = item.tweetAccount, authorUrl = item.authorUrl, urlCd = item.urlCd,
                    filePath = uri.toString(), duration = item.duration, pv = item.pv,
                    favorite = item.favorite, postedAt = item.postedAt,
                )
            }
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

    private suspend fun publish(
        temp: File,
        name: String,
        mime: String,
        directory: String,
        collection: Uri,
        record: (Uri) -> Unit = {},
    ) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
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
        val uri = checkNotNull(resolver.insert(collection, values)) { "创建文件失败" }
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, ready, null, null) == 1) { "未能保存文件" }
            }
            record(uri)
        } catch (failure: Exception) {
            runCatching { resolver.delete(uri, null, null) }.onFailure(failure::addSuppressed)
            throw failure
        }
    }
}
