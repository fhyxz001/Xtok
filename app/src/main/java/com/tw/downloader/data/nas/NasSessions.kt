package com.tw.downloader.data.nas

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.Closeable
import java.io.IOException
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

interface NasSession : Closeable {
    suspend fun list(path: String): List<NasEntry>
    override fun close()
}

object NasSessions {
    fun open(conn: NasConnection): NasSession = when (conn.protocol) {
        NasProtocol.WEBDAV -> WebDavSession(conn)
        NasProtocol.SMB -> SmbNasSession(conn)
    }
}

// ───────────────────────────── WebDAV ─────────────────────────────

class WebDavSession(private val conn: NasConnection) : NasSession {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun authHeader(): String? {
        if (conn.username.isEmpty() && conn.password.isEmpty()) return null
        return Credentials.basic(conn.username, conn.password)
    }

    override suspend fun list(path: String): List<NasEntry> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(NasUrls.webdavDirUrl(conn, path))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .header("User-Agent", "twAndroid/1.0")
            .apply { authHeader()?.let { header("Authorization", it) } }
            .build()
        client.newCall(request).readResponse { resp ->
            if (resp.code == 401 || resp.code == 403) throw IOException("认证失败（${resp.code}）")
            if (resp.code !in 200..299) throw IOException("WebDAV 请求失败（${resp.code}）")
            val text = resp.body?.string().orEmpty()
            parseWebDavMultiStatus(text, conn.basePath, path)
        }
    }

    override fun close() {
        runCatching { client.connectionPool.evictAll() }
    }

    private companion object {
        const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:">
  <d:prop>
    <d:displayname/>
    <d:getcontentlength/>
    <d:getlastmodified/>
    <d:resourcetype/>
  </d:prop>
</d:propfind>"""
    }
}

internal fun parseWebDavMultiStatus(
    xml: String,
    basePath: String,
    requestedRelPath: String,
): List<NasEntry> {
    val out = mutableListOf<NasEntry>()
    val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
    parser.setInput(StringReader(xml))

    var href = ""
    var displayName = ""
    var size = -1L
    var modifiedMs = 0L
    var isDir = false
    var inResponse = false

    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        if (event == XmlPullParser.START_TAG) {
            when (parser.name.substringAfter(':')) {
                "response" -> {
                    href = ""
                    displayName = ""
                    size = -1L
                    modifiedMs = 0L
                    isDir = false
                    inResponse = true
                }
                "href" -> if (inResponse) href = parser.nextText().trim()
                "displayname" -> if (inResponse) displayName = parser.nextText().trim()
                "getcontentlength" -> if (inResponse) {
                    size = parser.nextText().trim().toLongOrNull() ?: -1L
                }
                "getlastmodified" -> if (inResponse) modifiedMs = parseHttpDate(parser.nextText().trim())
                "collection" -> if (inResponse) isDir = true
            }
        } else if (event == XmlPullParser.END_TAG && parser.name.substringAfter(':') == "response") {
            inResponse = false
            buildEntry(
                href = href,
                displayName = displayName,
                size = size,
                modifiedMs = modifiedMs,
                isDirectory = isDir,
                basePath = basePath,
                requestedRelPath = requestedRelPath,
            )?.let { out.add(it) }
        }
        event = parser.next()
    }

    return out.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
}

private fun buildEntry(
    href: String,
    displayName: String,
    size: Long,
    modifiedMs: Long,
    isDirectory: Boolean,
    basePath: String,
    requestedRelPath: String,
): NasEntry? {
    if (href.isEmpty()) return null
    val encodedPath = when {
        href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true) ->
            href.toHttpUrlOrNull()?.encodedPath ?: return null
        else -> href.substringBefore('?').substringBefore('#')
    }
    val decodedRaw = NasUrls.decodePercent(encodedPath).trimEnd('/')
    val decoded = if (decodedRaw.startsWith("/")) decodedRaw else "/$decodedRaw"
    val base = basePath.trim().trim('/')
    val rel = when {
        base.isEmpty() -> decoded.trimStart('/')
        decoded == "/$base" -> ""
        decoded.startsWith("/$base/") -> decoded.removePrefix("/$base/")
        else -> return null
    }
    if (rel.isEmpty()) return null
    val requested = requestedRelPath.trim('/')
    if (rel == requested || !validNasPath(rel)) return null
    if (requested.isNotEmpty()) {
        if (!rel.startsWith("$requested/")) return null
        if (rel.removePrefix("$requested/").contains('/')) return null
    } else if (rel.contains('/')) {
        return null
    }
    val name = displayName.ifEmpty { rel.substringAfterLast('/') }
    if (name.isEmpty() || name.startsWith(".")) return null
    if (!isDirectory && !isVideoFileName(name)) return null
    return NasEntry(
        path = rel,
        name = name,
        isDirectory = isDirectory,
        size = size,
        modifiedMs = modifiedMs,
    )
}

private fun parseHttpDate(text: String): Long {
    if (text.isEmpty()) return 0L
    val patterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEEE, dd-MMM-yy HH:mm:ss zzz",
        "EEE MMM d HH:mm:ss yyyy",
    )
    for (pattern in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }.parse(text)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return 0L
}

// ───────────────────────────── SMB ─────────────────────────────

class SmbNasSession(private val conn: NasConnection) : NasSession {
    override suspend fun list(path: String): List<NasEntry> = withContext(Dispatchers.IO) {
        try {
            NasSmbPool.get(conn).list(path)
        } catch (first: Exception) {
            ensureActive()
            if (first is IllegalArgumentException) throw first
            // A stale TCP session: reconnect once and retry.
            NasSmbPool.close(conn.id)
            NasSmbPool.get(conn).list(path)
        }
    }

    override fun close() {
        // Keep the pooled connection alive; it is also used by the playback DataSource.
    }
}

class SmbHolder(private val conn: NasConnection) : Closeable {

    private val shareName: String
    private val baseSub: String
    private val client: SMBClient
    private val connection: Connection
    private val session: Session
    private val share: DiskShare

    init {
        val rawBase = conn.basePath.trim().trim('/')
        shareName = rawBase.substringBefore('/')
        baseSub = rawBase.substringAfter('/', "").trim('/')
        if (shareName.isEmpty()) {
            throw IllegalArgumentException("SMB 需要填写共享名，例如 video 或 video/电影")
        }
        val newClient = SMBClient(openSmbConfig())
        var newConnection: Connection? = null
        try {
            newConnection = newClient.connect(conn.host.trim(), conn.port)
            val rawUser = conn.username.trim()
            val auth = when {
                rawUser.isEmpty() -> AuthenticationContext.anonymous()
                else -> {
                    val slash = rawUser.indexOf('\\')
                    if (slash >= 0) {
                        AuthenticationContext(rawUser.substring(slash + 1), conn.password.toCharArray(), rawUser.substring(0, slash))
                    } else {
                        AuthenticationContext(rawUser, conn.password.toCharArray(), "")
                    }
                }
            }
            val newSession = newConnection.authenticate(auth)
            val newShare = newSession.connectShare(shareName) as? DiskShare
                ?: throw IllegalStateException("共享 $shareName 不是磁盘共享")
            client = newClient
            connection = newConnection
            session = newSession
            share = newShare
        } catch (e: Exception) {
            runCatching { newConnection?.close() }
            runCatching { newClient.close() }
            throw e
        }
    }

    fun list(relPath: String): List<NasEntry> {
        val target = joinPath(baseSub, relPath)
        val infos = share.list(target)
        return infos.mapNotNull { info ->
            val name = info.fileName
            if (!validNasPath(name) || name.contains('/') || name.startsWith(".") ||
                (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value) != 0L) return@mapNotNull null
            val dir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            if (!dir && !isVideoFileName(name)) return@mapNotNull null
            NasEntry(
                path = joinPath(relPath, name),
                name = name,
                isDirectory = dir,
                size = info.endOfFile,
                modifiedMs = runCatching { info.lastWriteTime.toEpochMillis() }.getOrDefault(0L),
            )
        }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

    fun openFile(relPath: String): com.hierynomus.smbj.share.File =
        share.openFile(
            joinPath(baseSub, relPath),
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )

    fun createFile(relPath: String) = share.openFile(
        joinPath(baseSub, relPath), EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.DELETE),
        null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_CREATE, null,
    )

    fun publish(file: com.hierynomus.smbj.share.File, relPath: String) {
        file.rename(joinPath(baseSub, relPath).replace('/', '\\'), false)
    }

    override fun close() {
        runCatching { share.close() }
        runCatching { session.close() }
        runCatching { connection.close() }
        runCatching { client.close() }
    }

    private fun joinPath(a: String, b: String): String =
        listOf(a.trim('/'), b.trim('/')).filter { it.isNotEmpty() }.joinToString("/")

    private companion object {
        fun openSmbConfig(): SmbConfig = SmbConfig.builder()
            .withReadBufferSize(1024 * 1024)
            .withWriteBufferSize(1024 * 1024)
            .withTransactBufferSize(1024 * 1024)
            .withTimeout(20, TimeUnit.SECONDS)
            .withSoTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}

object NasSmbPool {
    private class Cached(val connection: NasConnection, val holder: SmbHolder)

    private val cache = ConcurrentHashMap<String, Cached>()
    private val lock = Any()

    fun get(conn: NasConnection): SmbHolder {
        synchronized(lock) {
            val cached = cache[conn.id]
            if (cached != null && cached.connection == conn) return cached.holder
            cached?.holder?.let { runCatching { it.close() } }
            cache.remove(conn.id)
            val holder = SmbHolder(conn)
            cache[conn.id] = Cached(conn, holder)
            return holder
        }
    }

    fun close(id: String) {
        synchronized(lock) {
            cache.remove(id)?.holder?.let { runCatching { it.close() } }
        }
    }

    fun reset(conn: NasConnection) {
        close(conn.id)
        runCatching { get(conn) }
    }

    fun closeAll() {
        synchronized(lock) {
            cache.values.forEach { runCatching { it.holder.close() } }
            cache.clear()
        }
    }
}
