package com.tw.downloader.data.nas

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.util.UUID

@Serializable
enum class NasProtocol(val label: String) {
    WEBDAV("WebDAV"),
    OPENLIST("OpenList"),
    SMB("SMB"),
}

@Serializable
data class NasConnection(
    val id: String,
    val name: String,
    val protocol: NasProtocol,
    val host: String,
    val port: Int,
    val useTls: Boolean = false,
    val basePath: String = "",
    val username: String = "",
    @Transient val password: String = "",
    val rememberPassword: Boolean = true,
    val passwordRequired: Boolean = false,
) {
    val needsPassword: Boolean get() = passwordRequired && password.isEmpty()
    internal val supportsUpload: Boolean get() = protocol == NasProtocol.WEBDAV || protocol == NasProtocol.SMB
    override fun toString(): String = "NasConnection(id=$id, protocol=$protocol)"
}

/** A blank password may reuse an existing secret only for the same endpoint and account. */
internal fun NasConnection.withEditedPassword(existing: NasConnection?, clear: Boolean): NasConnection? {
    val next = when {
        password.isNotEmpty() -> password
        clear || existing == null -> ""
        existing.needsPassword -> return null
        existing.password.isNotEmpty() && existing.sourceKey() != sourceKey() -> return null
        else -> existing.password
    }
    return copy(password = next, passwordRequired = next.isNotEmpty())
}

/**
 * One file/folder on a NAS connection. [path] is always relative to the connection's
 * base directory, using '/' as separator and without a leading slash.
 */
@Serializable
data class NasEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
    val modifiedMs: Long = 0L,
    val sign: String = "",
)

private fun NasConnection.identity() = listOf(id, protocol, host, port, useTls, basePath, username)

/** A saved video can only be replayed with the original server and account, not a reused connection ID. */
internal fun NasConnection.sourceKey(): String =
    UUID.nameUUIDFromBytes(identity().joinToString("\u0000").toByteArray()).toString()

/** A server edit or a replacement at the same path must not reuse another video's cache. */
internal fun NasEntry.cacheKey(conn: NasConnection): String = UUID.nameUUIDFromBytes(
    (conn.identity() + listOf(path, size, modifiedMs)).joinToString("\u0000").toByteArray(),
).toString()

private val VIDEO_EXTENSIONS = setOf(
    "mp4", "mkv", "mov", "m4v", "webm", "avi", "ts", "flv", "wmv", "mpg", "mpeg", "3gp",
)

private val IMAGE_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "avif",
)

fun isVideoFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

fun isImageFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

fun isMediaFileName(name: String): Boolean =
    isVideoFileName(name) || isImageFileName(name)
