package com.tw.downloader.data.nas

import android.net.Uri
import java.io.ByteArrayOutputStream
import java.net.URLEncoder

object NasUrls {

    fun encodeSegment(segment: String): String =
        URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    fun encodePath(path: String): String =
        path.trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { encodeSegment(it) }

    fun webdavBase(conn: NasConnection): String {
        val scheme = if (conn.useTls) "https" else "http"
        val host = conn.host.trim()
        val authority = if (host.contains(':') && !host.startsWith("[")) "[$host]:${conn.port}" else "$host:${conn.port}"
        val base = conn.basePath.trim().trim('/')
        val pathPart = if (base.isEmpty()) "" else "/" + encodePath(base)
        return "$scheme://$authority$pathPart"
    }

    fun webdavDirUrl(conn: NasConnection, relPath: String): String {
        val base = webdavBase(conn)
        val p = relPath.trim('/')
        return if (p.isEmpty()) "$base/" else "$base/${encodePath(p)}/"
    }

    fun webdavFileUrl(conn: NasConnection, relPath: String): String =
        webdavBase(conn) + "/" + encodePath(relPath)

    fun openListOrigin(conn: NasConnection): String {
        val scheme = if (conn.useTls) "https" else "http"
        val host = conn.host.trim()
        val authority = if (host.contains(':') && !host.startsWith("[")) "[$host]:${conn.port}" else "$host:${conn.port}"
        return "$scheme://$authority"
    }

    fun openListApiUrl(conn: NasConnection, endpoint: String): String =
        openListOrigin(conn) + "/" + endpoint.trimStart('/')

    fun openListAbsPath(conn: NasConnection, relPath: String): String {
        val parts = listOf(conn.basePath.trim().trim('/'), relPath.trim().trim('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/")
        return if (parts.isEmpty()) "/" else "/$parts"
    }

    fun openListDirectUrl(conn: NasConnection, relPath: String, sign: String = ""): String {
        val abs = openListAbsPath(conn, relPath).trimStart('/')
        val base = if (abs.isEmpty()) openListOrigin(conn) + "/d/"
        else openListOrigin(conn) + "/d/" + encodePath(abs)
        return if (sign.isNotBlank()) "$base?sign=${URLEncoder.encode(sign, "UTF-8")}" else base
    }

    /** Matches scheme, host, and port so Authorization is never forwarded across cross-origin redirects. */
    fun isSameOrigin(conn: NasConnection, url: okhttp3.HttpUrl): Boolean {
        val expectedScheme = if (conn.useTls) "https" else "http"
        return url.scheme.equals(expectedScheme, ignoreCase = true) &&
            url.host.equals(conn.host.trim().trim('[', ']'), ignoreCase = true) &&
            url.port == conn.port
    }

    /**
     * Synthetic URI for SMB entries. The connection id is stored in authority and the
     * relative path in the (decoded) path component so SmbDataSource can resolve it.
     */
    fun smbUri(conn: NasConnection, relPath: String): String =
        Uri.Builder().scheme("smb").authority(conn.id).path(relPath).build().toString()

    fun decodePercent(text: String): String {
        if ('%' !in text) return text
        val out = ByteArrayOutputStream(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length) {
                val hi = hex(text[i + 1])
                val lo = hex(text[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val chunk = c.toString().toByteArray(Charsets.UTF_8)
            out.write(chunk, 0, chunk.size)
            i++
        }
        return out.toString("UTF-8")
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}
