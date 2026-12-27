package com.tw.downloader.data.nas

import kotlinx.serialization.Serializable

@Serializable
enum class NasProtocol(val label: String) {
    WEBDAV("WebDAV"),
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
    val password: String = "",
)

/**
 * One file/folder on a NAS connection. [path] is always relative to the connection's
 * base directory, using '/' as separator and without a leading slash.
 */
data class NasEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
    val modifiedMs: Long = 0L,
)

private val VIDEO_EXTENSIONS = setOf(
    "mp4", "mkv", "mov", "m4v", "webm", "avi", "ts", "flv", "wmv", "mpg", "mpeg", "3gp",
)

fun isVideoFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
