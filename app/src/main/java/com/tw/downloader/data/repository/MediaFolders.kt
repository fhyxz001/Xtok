package com.tw.downloader.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.compose.runtime.*
import com.tw.downloader.data.nas.isVideoFileName
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal const val DEFAULT_FOLDER = "Movies/TwDownloader"
internal fun folderName(key: String): String = if (key.isEmpty()) DEFAULT_FOLDER else
    runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(key)) }.getOrDefault("自定义目录")

/** Empty key = MediaStore; all other keys are persisted user-selected document trees. */
internal class MediaFolders(private val context: Context) {
    private val prefs = context.getSharedPreferences("media_folders", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    var trees by mutableStateOf(prefs.getStringSet("trees", emptySet()).orEmpty().toSet())
        private set
    var destination by mutableStateOf(prefs.getString("destination", "").orEmpty())
        private set
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun add(uri: Uri, saveHere: Boolean) {
        val key = uri.toString()
        val id = DocumentsContract.getTreeDocumentId(uri)
        if (uri.authority == "com.android.externalstorage.documents" && id == "primary:$DEFAULT_FOLDER") {
            if (saveHere) choose("")
            return
        }
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            if (saveHere) throw e
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        trees = trees + key
        prefs.edit().putStringSet("trees", trees).apply()
        if (saveHere) choose(key)
    }

    fun choose(key: String) {
        if (key.isNotEmpty()) {
            require(key in trees)
            check(resolver.persistedUriPermissions.any { it.uri.toString() == key && it.isWritePermission }) {
                "请从系统选择器重新授权此保存目录"
            }
        }
        destination = key
        prefs.edit().putString("destination", key).apply()
    }

    fun remove(key: String) {
        if (key !in trees) return
        if (destination == key) choose("")
        trees = trees - key
        prefs.edit().putStringSet("trees", trees).apply()
        val grant = resolver.persistedUriPermissions.find { it.uri.toString() == key } ?: return
        runCatching {
            resolver.releasePersistableUriPermission(grant.uri, if (grant.isWritePermission) flags else Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun files(key: String): List<TreeVideo> {
        val tree = Uri.parse(key)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        val files = mutableListOf<TreeVideo>()
        checkNotNull(resolver.query(children, projection, null, null, null)).use { c ->
            while (c.moveToNext()) {
                coroutineContext.ensureActive()
                val name = c.getString(1) ?: continue
                val type = c.getString(2).orEmpty()
                if (type == Document.MIME_TYPE_DIR || (!type.startsWith("video/") && !isVideoFileName(name))) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                files += TreeVideo(uri.toString(), name, c.getLong(3), c.getLong(4) / 1000)
            }
        }
        return files
    }
}

internal data class TreeVideo(val uri: String, val name: String, val size: Long, val modified: Long)
