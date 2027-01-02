package com.tw.downloader.data.nas

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.FileNotFoundException

@Serializable
internal data class ArchiveTarget(val source: String, val directory: String)

/** A failed upload never fails a published phone download. Never retarget queued files. */
internal class NasArchive(private val context: Context) {
    private val prefs = context.getSharedPreferences("nas_private", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    var target by mutableStateOf(prefs.getString("archive", null)?.let { runCatching { Json.decodeFromString<ArchiveTarget>(it) }.getOrNull() })
        private set
    var pending by mutableStateOf(prefs.getStringSet("outbox", emptySet()).orEmpty().toSet())
        private set
    var active by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    fun dismiss() { message = "" }

    fun configure(next: ArchiveTarget?) {
        if (target == next) return
        worker?.cancel()
        target = next
        pending = emptySet()
        message = ""
        active = false
        prefs.edit().putString("archive", next?.let { Json.encodeToString(it) }).remove("outbox").apply()
    }

    private fun save(files: Set<String>) {
        pending = files
        prefs.edit().putStringSet("outbox", files).apply()
    }

    /**
     * A phone copy that the user removed can never be archived. Any other problem is worth another try,
     * including a custom folder: its memory card may only be out for a moment.
     */
    private fun deleted(uri: Uri): Boolean = try {
        if (uri.authority == MediaStore.AUTHORITY) context.contentResolver.openFileDescriptor(uri, "r")?.close()
        false
    } catch (_: FileNotFoundException) {
        true
    } catch (_: Exception) {
        false
    }

    fun enqueue(uri: Uri) {
        if (target == null) return
        save(pending + uri.toString())
        retry()
    }

    fun retry() {
        val destination = target ?: return
        if (active || pending.isEmpty()) return
        active = true
        worker = scope.launch {
            val attempted = mutableSetOf<String>()
            var activeConn: NasConnection? = null
            var transfer: NasTransfer? = null
            try {
                while (isActive && target == destination) {
                    val uri = pending.firstOrNull { it !in attempted } ?: break
                    attempted += uri
                    if (withContext(Dispatchers.IO) { deleted(Uri.parse(uri)) }) {
                        save(pending - uri)
                        continue
                    }
                    // Reload on every file so an IP change confirmed mid-batch takes effect immediately.
                    val conn = withContext(Dispatchers.IO) {
                        NasStore(context).loadConnections().singleOrNull {
                            it.sourceKey() == destination.source && !it.needsPassword
                        }
                    } ?: run {
                        message = "归档连接不可用，请检查保存的密码"
                        return@launch
                    }
                    if (transfer == null || activeConn != conn) {
                        activeConn = conn
                        transfer = NasTransfer(conn)
                    }
                    try {
                        withContext(Dispatchers.IO) { transfer.upload(context, Uri.parse(uri), destination.directory) }
                        ensureActive()
                        save(pending - uri)
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Keep this URI for explicit retry. */ }
                }
                if (target == destination) {
                    message = if (pending.isEmpty()) "自动归档完成" else "归档失败：请检查同名文件、空间或连接"
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "归档连接不可用，请检查保存的密码" }
            finally { if (isActive) active = false }
        }
    }
}
