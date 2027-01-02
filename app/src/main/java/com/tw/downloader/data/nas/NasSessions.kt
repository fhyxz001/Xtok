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
        NasProtocol.OPENLIST -> OpenListSession(conn)
        NasProtocol.SMB -> SmbNasSession(conn)
    }
}

// ───────────────────────────── OpenList / AList ─────────────────────────────

/** Shared in-memory OpenList/AList auth & origin-scoped HTTP helpers (never persists tokens). */
internal object OpenListAuth {
    private val lock = Any()
    private val tokenCache = mutableMapOf<String, String>()
    private val authClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** One pool for all servers, with the rules of the server that is asked. */
    private fun authHttp(conn: NasConnection) = authClient.newBuilder().protect(conn).build()

    // A login token belongs to the server that issued it, so a moved NAS has to sign in again.
    private fun cacheKey(conn: NasConnection): String =
        "${conn.secretBinding()}\u0000${conn.password.hashCode()}\u0000${conn.password.length}"

    fun clear(conn: NasConnection) {
        synchronized(lock) { tokenCache.remove(cacheKey(conn)) }
    }

    /** Returns static API token (empty username) or cached/fresh JWT from POST /api/auth/login. */
    fun getTokenBlocking(conn: NasConnection, forceRefresh: Boolean = false): String? {
        if (conn.username.isBlank() && conn.password.isNotBlank()) return conn.password
        if (conn.username.isBlank() || conn.password.isBlank()) return null
        val key = cacheKey(conn)
        synchronized(lock) {
            if (!forceRefresh) tokenCache[key]?.let { return it }
        }
        val payload = """{"username":${jsonEscape(conn.username)},"password":${jsonEscape(conn.password)}}"""
        val request = Request.Builder()
            .url(NasUrls.openListApiUrl(conn, "/api/auth/login"))
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", "twAndroid/1.0")
            .build()
        val fetched = authHttp(conn).newCall(request).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) throw IOException("认证失败（${resp.code}）")
            if (!resp.isSuccessful) throw IOException("OpenList 登录失败（${resp.code}）")
            val body = resp.body?.string().orEmpty()
            val root = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
            }.getOrNull() ?: throw IOException("OpenList 登录响应异常")
            val code = (root["code"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
            if (code != 200) {
                val msg = (root["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                throw IOException("OpenList 登录失败：${msg.ifEmpty { code?.toString().orEmpty() }}")
            }
            val data = root["data"] as? kotlinx.serialization.json.JsonObject
            val next = (data?.get("token") as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
            if (next.isEmpty()) throw IOException("OpenList 未返回 token")
            next
        }
        synchronized(lock) { tokenCache[key] = fetched }
        return fetched
    }

    /**
     * Resolves an OpenList direct URL (using entry.sign when present, otherwise POST /api/fs/get raw_url)
     * so signed /d/ links and 115/cloud-storage redirects work without leaking Authorization to CDNs.
     */
    fun resolveDownloadUrlBlocking(conn: NasConnection, entry: NasEntry): String {
        if (entry.sign.isNotBlank()) return NasUrls.openListDirectUrl(conn, entry.path, entry.sign)
        val absPath = NasUrls.openListAbsPath(conn, entry.path)
        val token = runCatching { getTokenBlocking(conn) }.getOrNull()
        val rawUrl = runCatching {
            val payload = """{"path":${jsonEscape(absPath)},"password":""}"""
            val request = Request.Builder()
                .url(NasUrls.openListApiUrl(conn, "/api/fs/get"))
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("User-Agent", "twAndroid/1.0")
                .apply { if (!token.isNullOrBlank()) header("Authorization", token) }
                .build()
            authHttp(conn).newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val root = runCatching {
                    kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject
                }.getOrNull() ?: return@use null
                val code = (root["code"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
                if (code != 200) return@use null
                val data = root["data"] as? kotlinx.serialization.json.JsonObject ?: return@use null
                val sign = (data["sign"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                val raw = (data["raw_url"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                when {
                    raw.startsWith("https://") || raw.startsWith("http://") -> raw
                    sign.isNotBlank() -> NasUrls.openListDirectUrl(conn, entry.path, sign)
                    else -> null
                }
            }
        }.getOrNull()
        return rawUrl ?: NasUrls.openListDirectUrl(conn, entry.path)
    }

    /** Follows redirects with Authorization stripped on every non-same-origin hop. */
    fun originScopedClient(
        conn: NasConnection,
        readTimeoutSec: Long = 30,
        followRedirects: Boolean = true,
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .protect(conn)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            if (NasUrls.isSameOrigin(conn, req.url)) {
                val auth = when (conn.protocol) {
                    NasProtocol.WEBDAV -> if (conn.username.isNotEmpty() || conn.password.isNotEmpty()) {
                        Credentials.basic(conn.username, conn.password)
                    } else null
                    NasProtocol.OPENLIST -> runCatching { getTokenBlocking(conn) }.getOrNull()
                    NasProtocol.SMB -> null
                }
                val builder = req.newBuilder()
                if (!auth.isNullOrBlank()) builder.header("Authorization", auth)
                else builder.removeHeader("Authorization")
                chain.proceed(builder.build())
            } else {
                // Never forward OpenList/WebDAV credentials to third-party storage CDNs.
                chain.proceed(req.newBuilder().removeHeader("Authorization").build())
            }
        }
        .build()

    /** Resolves HTTP redirects for native Stagefright/MediaMetadataRetriever without forwarding auth headers. */
    fun resolveFinalUrlForRetriever(conn: NasConnection, startUrl: String): Pair<String, Map<String, String>> {
        val noRedirectClient = originScopedClient(conn, readTimeoutSec = 10, followRedirects = false)
        var current = startUrl
        // Stop at the first answer that is not a redirect. Most servers reply directly.
        for (hop in 0 until 5) {
            val req = Request.Builder().url(current).header("Range", "bytes=0-0").header("User-Agent", "twAndroid/1.0").build()
            val location = runCatching {
                noRedirectClient.newCall(req).execute().use { resp ->
                    if (resp.isRedirect) resp.header("Location") else null
                }
            }.getOrNull() ?: break
            current = current.toHttpUrlOrNull()?.resolve(location)?.toString() ?: break
        }
        val finalHttp = current.toHttpUrlOrNull()
        val headers = if (finalHttp != null && NasUrls.isSameOrigin(conn, finalHttp)) {
            conn.requireSafeTransport()
            val auth = when (conn.protocol) {
                NasProtocol.WEBDAV -> if (conn.username.isNotEmpty() || conn.password.isNotEmpty()) {
                    Credentials.basic(conn.username, conn.password)
                } else null
                NasProtocol.OPENLIST -> runCatching { getTokenBlocking(conn) }.getOrNull()
                NasProtocol.SMB -> null
            }
            if (!auth.isNullOrBlank()) mapOf("Authorization" to auth) else emptyMap()
        } else emptyMap()
        return current to headers
    }

    private fun jsonEscape(value: String): String =
        kotlinx.serialization.json.JsonPrimitive(value).toString()
}

class OpenListSession(private val conn: NasConnection) : NasSession {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .protect(conn)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun list(path: String): List<NasEntry> = withContext(Dispatchers.IO) {
        try {
            listWithToken(path, forceRefresh = false)
        } catch (e: UnauthorizedOpenListException) {
            if (conn.username.isNotBlank() && conn.password.isNotBlank()) {
                OpenListAuth.clear(conn)
                listWithToken(path, forceRefresh = true)
            } else {
                throw IOException("认证失败（401）")
            }
        }
    }

    private suspend fun listWithToken(path: String, forceRefresh: Boolean): List<NasEntry> {
        val auth = OpenListAuth.getTokenBlocking(conn, forceRefresh = forceRefresh)
        val absPath = NasUrls.openListAbsPath(conn, path)
        val payload = """{"path":${jsonEscape(absPath)},"password":"","page":1,"per_page":0,"refresh":false}"""
        val request = Request.Builder()
            .url(NasUrls.openListApiUrl(conn, "/api/fs/list"))
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", "twAndroid/1.0")
            .apply { if (!auth.isNullOrBlank()) header("Authorization", auth) }
            .build()
        return client.newCall(request).readResponse { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw UnauthorizedOpenListException()
            }
            if (!resp.isSuccessful) throw IOException("OpenList 请求失败（${resp.code}）")
            parseOpenListList(resp.body?.string().orEmpty(), path)
        }
    }

    override fun close() {
        runCatching { client.connectionPool.evictAll() }
    }

    private fun jsonEscape(value: String): String =
        kotlinx.serialization.json.JsonPrimitive(value).toString()

    private class UnauthorizedOpenListException : IOException("认证失败")
}

internal fun parseOpenListList(jsonText: String, requestedRelPath: String): List<NasEntry> {
    val root = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(jsonText) as? kotlinx.serialization.json.JsonObject
    }.getOrNull() ?: throw IOException("OpenList 响应格式异常")
    val code = (root["code"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
    if (code != 200) {
        val msg = (root["message"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        throw IOException(if (msg.contains("auth", true) || code == 401) "认证失败" else "OpenList 错误：$msg")
    }
    val data = root["data"] as? kotlinx.serialization.json.JsonObject ?: return emptyList()
    val content = data["content"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
    val prefix = requestedRelPath.trim('/')
    return content.mapNotNull { el ->
        val obj = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
        val name = (obj["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        if (name.isEmpty() || name.startsWith(".") || name.contains('/')) return@mapNotNull null
        val isDir = (obj["is_dir"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
        if (!isDir && !isMediaFileName(name)) return@mapNotNull null
        val size = (obj["size"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: -1L
        val modified = (obj["modified"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        val modifiedMs = runCatching { java.time.Instant.parse(modified).toEpochMilli() }.getOrDefault(0L)
        val sign = (obj["sign"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
        val rel = if (prefix.isEmpty()) name else "$prefix/$name"
        NasEntry(path = rel, name = name, isDirectory = isDir, size = size, modifiedMs = modifiedMs, sign = sign)
    }.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
}

// ───────────────────────────── WebDAV ─────────────────────────────

class WebDavSession(private val conn: NasConnection) : NasSession {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .protect(conn)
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
    if (!isDirectory && !isMediaFileName(name)) return null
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
            newConnection = newClient.connect(homeHost(conn.host), conn.port)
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
    private val locks = ConcurrentHashMap<String, Any>()
    // Connecting can take 20 seconds. An unreachable server must not hold up the others.
    private fun lock(id: String): Any = locks.getOrPut(id) { Any() }

    fun get(conn: NasConnection): SmbHolder {
        synchronized(lock(conn.id)) {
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
        synchronized(lock(id)) {
            cache.remove(id)?.holder?.let { runCatching { it.close() } }
        }
    }
}
