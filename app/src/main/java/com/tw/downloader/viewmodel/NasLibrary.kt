package com.tw.downloader.viewmodel

import android.net.Uri
import androidx.compose.runtime.*
import com.tw.downloader.TwApp
import com.tw.downloader.data.download.DownloadStore
import com.tw.downloader.data.local.SnapshotFile
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.nas.*
import kotlinx.coroutines.*
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

internal class NasLibrary(private val app: TwApp, private val scope: CoroutineScope) {
    val archive = app.archive
    private val file = SnapshotFile(app.noBackupFilesDir.resolve("nas-library.json"),
        MapSerializer(String.serializer(), NasIndex.serializer()))
    private var data by mutableStateOf(emptyMap<String, NasIndex>())
    private var operation: Job? = null
    var ready by mutableStateOf(false)
        private set
    var progress by mutableStateOf("")
        private set
    var result by mutableStateOf("")
    val busy get() = progress.isNotEmpty()
    operator fun get(conn: NasConnection?) = data[conn?.sourceKey()] ?: NasIndex()

    init {
        scope.launch {
            try {
                data = withContext(Dispatchers.IO) {
                    file.read().orEmpty().mapValues { (_, index) ->
                        index.copy(offline = index.offline.filter { (key, entry) ->
                            val local = app.offlineFile(key)
                            local.isFile && local.length() > 0 && (entry.size < 0 || local.length() == entry.size)
                        })
                    }
                }
                ready = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { result = "媒体库读取失败，原索引已保留" }
        }
    }

    fun allVideos(connections: List<NasConnection>): List<VideoEntry> = connections.flatMap { conn ->
        val index = get(conn)
        (index.videos + index.offline.values).distinct().map { it.video(conn) }
    }

    fun inactiveCount(connections: List<NasConnection>): Int {
        val current = connections.mapTo(hashSetOf()) { it.sourceKey() }
        return data.filterKeys { it !in current }.values.sumOf { it.offline.size }
    }

    fun clearInactive(connections: List<NasConnection>) = run("清理失联副本") {
        val current = connections.mapTo(hashSetOf()) { it.sourceKey() }
        val removed = data.filterKeys { it !in current }
        withContext(Dispatchers.IO) {
            removed.values.forEach { index ->
                index.offline.keys.forEach { key -> app.offlineFile(key).let { check(!it.exists() || it.delete()) } }
            }
        }
        val next = data - removed.keys
        file.write(next)
        data = next
    }

    fun cached(video: VideoEntry) = video.isNas && data[video.nasSourceKey]?.offline?.containsKey(video.id.removePrefix("nas:")) == true

    suspend fun offlineUri(video: VideoEntry): String? {
        if (!video.isNas) return null
        val key = video.id.removePrefix("nas:")
        val entry = data[video.nasSourceKey]?.offline?.get(key) ?: return null
        return withContext(Dispatchers.IO) {
            val file = app.offlineFile(key)
            if (file.isFile && file.length() > 0 && (entry.size < 0 || entry.size == file.length())) Uri.fromFile(file).toString() else null
        }
    }

    fun cancel() { operation?.cancel() }

    private fun run(label: String, action: suspend () -> Unit): Boolean {
        if (!ready || busy) return false
        progress = label
        result = ""
        operation = scope.launch {
            try { action() }
            catch (e: CancellationException) { result = "已停止，已完成的文件仍保留"; throw e }
            catch (_: Exception) { result = "$label 失败，请检查网络、授权与存储空间" }
            finally { progress = "" }
        }
        return true
    }

    private suspend fun commit(conn: NasConnection, index: NasIndex) = withContext(NonCancellable) {
        val next = data + (conn.sourceKey() to index)
        file.write(next)
        data = next
    }

    fun scan(conn: NasConnection, roots: Set<String>) = run("扫描目录") {
        require(!conn.needsPassword && roots.isNotEmpty())
        val videos = withContext(Dispatchers.Default) {
            NasSessions.open(conn).use { session ->
                scanNas(roots, session::list) { folders, count -> progress = "已扫描 $folders 个目录 · $count 个视频" }
            }
        }
        currentCoroutineContext().ensureActive()
        commit(conn, get(conn).copy(roots = roots, videos = videos))
        result = "索引已更新 · ${videos.size} 个视频"
    }

    fun removeRoot(conn: NasConnection, root: String) = run("移除索引") {
        commit(conn, get(conn).removeRoot(root))
    }

    fun removeOffline(conn: NasConnection, entries: List<NasEntry>) = run("移除离线副本") {
        val keys = entries.map { it.cacheKey(conn) }.intersect(get(conn).offline.keys)
        withContext(Dispatchers.IO) { keys.forEach { key -> app.offlineFile(key).let { check(!it.exists() || it.delete()) } } }
        commit(conn, get(conn).copy(offline = get(conn).offline - keys))
    }

    private fun <T> batch(label: String, items: List<T>, done: () -> Unit, transfer: suspend (T) -> Unit) = run(label) {
        val outcome = runNasBatch(items, { current, total -> progress = "$label $current / $total" }, transfer)
        result = "$label 完成 ${outcome.completed} 个" + if (outcome.failed > 0) " · 失败 ${outcome.failed} 个，请检查同名文件、连接及空间" else ""
        done()
    }

    fun upload(conn: NasConnection, directory: String, uris: List<Uri>, done: () -> Unit): Boolean {
        if (uris.isEmpty() || !conn.supportsUpload || conn.needsPassword || !validNasPath(directory)) return false
        val transfer by lazy { NasTransfer(conn) }
        return batch("上传", uris, done) { uri ->
            withContext(Dispatchers.IO) { transfer.upload(app, uri, directory) }
        }
    }

    fun download(conn: NasConnection, entries: List<NasEntry>, offline: Boolean, done: () -> Unit) {
        val folder = app.folders.destination
        val store = DownloadStore(app, app.repo)
        val transfer by lazy { NasTransfer(conn) }
        batch(if (offline) "离线缓存" else "保存到手机", entries, done) { entry ->
            val key = entry.cacheKey(conn)
            val target = app.offlineFile(key)
            val existing = key in get(conn).offline
            withContext(Dispatchers.IO) {
                val dir = target.parentFile!!
                check(dir.isDirectory || dir.mkdirs())
                val useExisting = existing && target.isFile && target.length() > 0 && (entry.size < 0 || target.length() == entry.size)
                val temp = if (useExisting) target else File.createTempFile("transfer-", ".part", dir)
                try {
                    if (!useExisting) {
                        check(android.os.StatFs(dir.path).availableBytes > entry.size)
                        transfer.download(entry, temp)
                    }
                    ensureActive()
                    if (offline) {
                        if (!useExisting) withContext(Dispatchers.Main.immediate + NonCancellable) {
                            withContext(Dispatchers.IO) { check(temp.renameTo(target)) }
                            try { commit(conn, get(conn).copy(offline = get(conn).offline + (key to entry))) }
                            catch (e: Exception) {
                                withContext(Dispatchers.IO) { target.delete() }
                                throw e
                            }
                        }
                    } else {
                        val name = entry.path.substringAfterLast('/')
                        require(validNasPath(name) && isVideoFileName(name))
                        store.publishNas(temp, name, folder)
                    }
                } finally { if (!useExisting) temp.delete() }
            }
        }
    }
}

internal data class NasBatchResult(val completed: Int, val failed: Int)

internal suspend fun <T> runNasBatch(
    items: List<T>,
    onProgress: (current: Int, total: Int) -> Unit,
    transfer: suspend (T) -> Unit,
): NasBatchResult {
    val unique = items.distinct()
    val context = currentCoroutineContext()
    var failed = 0
    unique.forEachIndexed { index, item ->
        context.ensureActive()
        onProgress(index + 1, unique.size)
        try { transfer(item) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed++ }
    }
    context.ensureActive()
    return NasBatchResult(unique.size - failed, failed)
}
