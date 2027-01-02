package com.tw.downloader.data.nas

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.*
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun uploadPath(directory: String, name: String): String {
    require(validNasPath(directory) && validNasPath(name) && '/' !in name && !name.startsWith('.') && isVideoFileName(name))
    return if (directory.isEmpty()) name else "$directory/$name"
}

internal fun Context.offlineFile(key: String): File {
    require(UUID.fromString(key).toString() == key)
    return noBackupFilesDir.resolve("nas-offline/$key")
}

/** No redirects, retries or proxy credentials from the public feed on authenticated transfers. */
internal class NasTransfer(private val conn: NasConnection, client: OkHttpClient? = null) {
    init { require(!conn.needsPassword) }
    private val http by lazy {
        (client?.newBuilder() ?: OkHttpClient.Builder()).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .proxySelector(LanDirectSelector())
            .readTimeout(45, TimeUnit.SECONDS).writeTimeout(45, TimeUnit.SECONDS).build()
    }
    // Cleaning up after a cancelled or broken upload must not keep the user waiting.
    private val cleanup by lazy { http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build() }
    private fun request(path: String) = Request.Builder().url(NasUrls.webdavFileUrl(conn, path)).apply {
        if (conn.username.isNotEmpty() || conn.password.isNotEmpty()) header("Authorization", Credentials.basic(conn.username, conn.password))
    }

    private val openListHttp by lazy {
        OpenListAuth.originScopedClient(conn, readTimeoutSec = 45, followRedirects = true)
    }

    private suspend fun read(path: String, entry: NasEntry? = null, copy: (InputStream) -> Unit) {
        require(validNasPath(path) && path.isNotEmpty())
        when (conn.protocol) {
            NasProtocol.WEBDAV -> http.newCall(request(path).build()).readResponse { response ->
                check(response.code == 200)
                copy(checkNotNull(response.body).byteStream())
            }
            NasProtocol.OPENLIST -> {
                val targetUrl = if (entry != null) {
                    OpenListAuth.resolveDownloadUrlBlocking(conn, entry)
                } else {
                    NasUrls.openListDirectUrl(conn, path)
                }
                val req = Request.Builder().url(targetUrl).header("User-Agent", "twAndroid/1.0").build()
                openListHttp.newCall(req).readResponse { response ->
                    check(response.isSuccessful)
                    copy(checkNotNull(response.body).byteStream())
                }
            }
            NasProtocol.SMB -> NasSmbPool.get(conn).openFile(path).use { it.inputStream.use(copy) }
        }
    }

    suspend fun download(entry: NasEntry, temp: File) {
        val job = currentCoroutineContext().job
        require(!entry.isDirectory)
        temp.outputStream().use { output -> read(entry.path, entry) { it.copyChecked(output, job) } }
        check(temp.length() > 0L && (entry.size < 0 || entry.size == temp.length()))
    }

    suspend fun upload(context: Context, uri: Uri, directory: String) {
        require(uri.scheme == "content")
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            check(it.moveToFirst()); it.getString(0)
        } ?: error("文件名不可用")
        val temp = File.createTempFile("upload-", ".part", context.cacheDir)
        try {
            checkNotNull(resolver.openInputStream(uri)).use { input -> uploadInput(input, temp, directory, name) }
        } finally { temp.delete() }
    }

    internal suspend fun uploadInput(input: InputStream, temp: File, directory: String, name: String) {
        val destination = uploadPath(directory, name)
        val staging = directory.takeIf { it.isNotEmpty() }?.plus("/").orEmpty() + ".tw-${UUID.randomUUID()}.part"
        val job = currentCoroutineContext().job
        val digest = MessageDigest.getInstance("SHA-256")
        temp.outputStream().use { input.copyChecked(it, job, digest) }
        check(temp.length() > 0)
        suspend fun verify() {
            val remote = MessageDigest.getInstance("SHA-256")
            read(staging) { it.copyChecked(null, job, remote) }
            check(remote.digest().contentEquals(digest.digest()))
            job.ensureActive()
        }
        when (conn.protocol) {
            NasProtocol.WEBDAV -> {
                val put = request(staging).header("If-None-Match", "*").put(temp.asRequestBody()).build()
                try {
                    // Also inside the guard: many servers keep the partial file of an interrupted PUT.
                    http.newCall(put).readResponse { check(it.code == 201 || it.code == 204) }
                    verify()
                    val move = request(staging).method("MOVE", null).header("Overwrite", "F")
                        .header("Destination", NasUrls.webdavFileUrl(conn, destination)).build()
                    http.newCall(move).readResponse { check(it.code == 201) }
                } catch (e: Exception) {
                    // Only our own newly created, random staging resource, never the destination.
                    withContext(NonCancellable) {
                        runCatching { cleanup.newCall(request(staging).delete().build()).readResponse { } }
                    }
                    throw e
                }
            }
            NasProtocol.OPENLIST -> throw UnsupportedOperationException("OpenList 暂不支持直接上传，请使用 WebDAV 上传")
            NasProtocol.SMB -> {
                val holder = NasSmbPool.get(conn)
                holder.createFile(staging).use { file ->
                    try {
                        temp.inputStream().use { local ->
                            val buffer = ByteArray(256 * 1024)
                            var offset = 0L
                            while (true) {
                                job.ensureActive()
                                val count = local.read(buffer)
                                if (count < 0) break
                                check(file.write(buffer, offset, 0, count) == count.toLong())
                                offset += count
                            }
                        }
                        verify()
                        holder.publish(file, destination)
                    } catch (e: Exception) {
                        runCatching { file.deleteOnClose() }
                        throw e
                    }
                }
            }
        }
    }
}

private fun InputStream.copyChecked(output: OutputStream?, job: Job, digest: MessageDigest? = null) {
    val buffer = ByteArray(256 * 1024)
    while (true) {
        job.ensureActive()
        val count = read(buffer)
        if (count < 0) return
        digest?.update(buffer, 0, count)
        output?.write(buffer, 0, count)
    }
}
