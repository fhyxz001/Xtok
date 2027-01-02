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
    /** The address this connection was first saved with. Empty until the same NAS moves to a new IP. */
    val identityHost: String = "",
    /** A password is stored but the keystore cannot open it right now. That is not the same as having none. */
    @Transient val locked: Boolean = false,
) {
    val needsPassword: Boolean get() = passwordRequired && password.isEmpty()
    internal val supportsUpload: Boolean get() = protocol == NasProtocol.WEBDAV || protocol == NasProtocol.SMB
    override fun toString(): String = "NasConnection(id=$id, protocol=$protocol)"
}

/** A blank password may reuse an existing secret only for the same endpoint and account. */
internal fun NasConnection.withEditedPassword(existing: NasConnection?, clear: Boolean, sameDevice: Boolean = false): NasConnection? {
    val next = when {
        password.isNotEmpty() -> password
        clear || existing == null -> ""
        existing.needsPassword -> return null
        // [sameDevice]: the user explicitly said this is the same NAS at a new address.
        sameDevice && existing.sourceKey() == sourceKey() -> existing.password
        existing.password.isNotEmpty() && existing.secretBinding() != secretBinding() -> return null
        else -> existing.password
    }
    return copy(password = next, passwordRequired = next.isNotEmpty(), locked = false)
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

// History, offline copies, indexes, bookmarks and the archive target are all keyed by this.
private fun NasConnection.identity() = listOf(id, protocol, identityHost.ifEmpty { host }, port, useTls, basePath, username)

/** The same NAS at a new address. Only call this after the user confirmed that it is the same device. */
internal fun NasConnection.movedTo(next: String): NasConnection {
    val original = identityHost.ifEmpty { host }
    return copy(host = next, identityHost = if (original == next) "" else original)
}

/** What the user sees and confirms before an account is sent there. */
internal fun NasConnection.origin(): String =
    if (protocol == NasProtocol.SMB) "smb://${host.trim()}:$port" else NasUrls.openListOrigin(this)

/** What a stored password is sealed to: the account, and the address it will really be sent to. */
internal fun NasConnection.secretBinding(): String =
    if (identityHost.isEmpty() || identityHost == host) sourceKey() else sourceKey() + "\u0000" + host

/** Saved videos remember the address of their day. Replace only scheme, host and port, never the path. */
internal fun NasConnection.rebase(src: String): String {
    if (protocol == NasProtocol.SMB || !src.startsWith("http")) return src
    val path = src.substringAfter("://", "").substringAfter('/', "")
    return NasUrls.openListOrigin(this) + "/" + path
}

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
