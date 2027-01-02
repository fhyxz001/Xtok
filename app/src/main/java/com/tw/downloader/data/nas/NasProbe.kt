package com.tw.downloader.data.nas

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.tw.downloader.data.network.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

/** The services one NAS address can offer, in the order they are shown. */
internal enum class NasServiceKind(val label: String, val use: String) {
    DOWNLOAD("下载服务", "推送下载、媒体库和同步"),
    WEBDAV("WebDAV", "浏览、播放和上传文件"),
    SMB("SMB", "浏览、播放和上传文件"),
    OPENLIST("OpenList", "播放网盘里的视频");

    val protocol get() = when (this) {
        DOWNLOAD -> null
        WEBDAV -> NasProtocol.WEBDAV
        SMB -> NasProtocol.SMB
        OPENLIST -> NasProtocol.OPENLIST
    }

    companion object {
        fun of(protocol: NasProtocol) = entries.first { it.protocol == protocol }
    }
}

internal sealed interface ProbeOutcome {
    /** [anonymous] means the service answered without asking for an account. */
    data class Found(val port: Int, val tls: Boolean, val anonymous: Boolean = false, val name: String = "") : ProbeOutcome
    /** A service older than api_level 2: it can only be connected with the 24 character key. */
    data object Legacy : ProbeOutcome
    data class Missing(val reason: String) : ProbeOutcome
}

/** A port outside the valid range would crash the address builder instead of failing the probe. */
private fun NasServiceHint?.usable(): NasServiceHint? = this?.takeIf { it.port in 1..65535 }

/** Finds out what is running at one address. No probe ever carries a user name, password or token. */
internal class NasProbe(
    private val api: NasApi = NasApi(),
    http: OkHttpClient? = null,
    private val portOpen: suspend (String, Int, Int) -> Boolean = ::tcpOpen,
) {
    private val client by lazy {
        (http ?: nasHttp()).newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    }

    suspend fun download(base: HttpUrl): ProbeOutcome = attempt("没有找到下载服务。请确认容器已启动，端口是 ${base.port}") {
        try {
            val hello = api.hello(base)
            when {
                hello.service != "xtok-nas" -> ProbeOutcome.Missing("端口 ${base.port} 上是其他程序，请检查端口")
                !hello.enabled -> ProbeOutcome.Missing("下载服务已在网页后台关闭，打开后再试")
                else -> ProbeOutcome.Found(base.port, base.isHttps, name = hello.name.take(40))
            }
        } catch (e: NasApiException) {
            if (api.isLegacyService(base)) ProbeOutcome.Legacy
            else ProbeOutcome.Missing("端口 ${base.port} 上是其他程序，请检查端口")
        }
    }

    suspend fun webdav(host: String, hint: NasServiceHint?, preferTls: Boolean = false): ProbeOutcome {
        val raw = hint.usable()?.let { listOf(it.port to it.tls) }
            ?: if (preferTls) listOf(5006 to true, 5005 to false) else listOf(5005 to false, 5006 to true)
        val candidates = if (allowsCleartext(host)) raw else raw.filter { it.second }
        if (candidates.isEmpty()) return ProbeOutcome.Missing("外网地址必须使用 HTTPS，已跳过明文探测")
        return first(candidates, "没有找到 WebDAV。需要时请在 NAS 上开启它") { port, tls ->
            val request = Request.Builder().url(root(host, port, tls)).header("Depth", "0").method("PROPFIND", null).build()
            client.newCall(request).readResponse { response ->
                when {
                    response.code == 207 -> ProbeOutcome.Found(port, tls, anonymous = true)
                    response.code == 401 || response.header("DAV") != null -> ProbeOutcome.Found(port, tls)
                    else -> null
                }
            }
        }
    }

    suspend fun openList(host: String, hint: NasServiceHint?, preferTls: Boolean = false): ProbeOutcome {
        val raw = hint.usable()?.let { listOf(it.port to it.tls) }
            ?: if (preferTls) listOf(5244 to true, 5244 to false) else listOf(5244 to false)
        val candidates = if (allowsCleartext(host)) raw else raw.filter { it.second }
        if (candidates.isEmpty()) return ProbeOutcome.Missing("外网地址必须使用 HTTPS，已跳过明文探测")
        return first(candidates, "没有找到 OpenList。没有安装可以忽略") { port, tls ->
            val url = root(host, port, tls).newBuilder().addPathSegments("api/public/settings").build()
            client.newCall(Request.Builder().url(url).build()).readResponse { response ->
                if (isOpenList(response)) ProbeOutcome.Found(port, tls) else null
            }
        }
    }

    suspend fun smb(host: String, hint: NasServiceHint?): ProbeOutcome {
        if (!allowsCleartext(host)) return ProbeOutcome.Missing("外网地址不支持明文 SMB，请在局域网内使用")
        val port = hint.usable()?.port ?: 445
        return if (withContext(Dispatchers.IO) { portOpen(host, port, 2_500) }) ProbeOutcome.Found(port, false)
        else ProbeOutcome.Missing("没有找到 SMB。需要时请在 NAS 上开启文件共享")
    }

    private fun isOpenList(response: Response): Boolean {
        val source = response.body?.source() ?: return false
        if (!response.isSuccessful || source.request(256 * 1024L)) return false
        val root = runCatching { nasJson.parseToJsonElement(source.readUtf8()) as? JsonObject }.getOrNull() ?: return false
        return (root["code"] as? JsonPrimitive)?.content == "200" && root["data"] is JsonObject
    }

    private fun root(host: String, port: Int, tls: Boolean) =
        HttpUrl.Builder().scheme(if (tls) "https" else "http").host(host.trim('[', ']')).port(port).build()

    /** Keep the most useful explanation: a bad certificate says more than a closed port. */
    private suspend fun first(candidates: List<Pair<Int, Boolean>>, missing: String,
                              check: suspend (Int, Boolean) -> ProbeOutcome?): ProbeOutcome = withContext(Dispatchers.IO) {
        var reason = missing
        for ((port, tls) in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                check(port, tls)?.let { return@withContext it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SSLException) {
                reason = "端口 $port 的 HTTPS 证书不受信任。请开启 HTTP 端口，或换成受信任的证书"
            } catch (_: IOException) {
                // Try the next well-known port.
            }
        }
        ProbeOutcome.Missing(reason)
    }

    private suspend fun attempt(missing: String, check: suspend () -> ProbeOutcome): ProbeOutcome = try {
        check()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SSLException) {
        ProbeOutcome.Missing(nasFailure(e))
    } catch (_: Exception) {
        ProbeOutcome.Missing(missing)
    }
}

private suspend fun tcpOpen(host: String, port: Int, timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
    try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true }
    } catch (_: IOException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}

internal data class FoundNas(val address: HttpUrl, val name: String)

/** Looks for the download service on the phone's own subnet, one short connection per address. */
internal suspend fun scanLan(
    hosts: List<String>,
    api: NasApi = NasApi(nasHttp().newBuilder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()),
    portOpen: suspend (String, Int, Int) -> Boolean = ::tcpOpen,
    progress: (Float) -> Unit = {},
    found: (FoundNas) -> Unit,
) = coroutineScope {
    val next = AtomicInteger()
    val done = AtomicInteger()
    repeat(minOf(SCAN_WORKERS, hosts.size)) {
        launch(Dispatchers.IO) {
            while (true) {
                val host = hosts.getOrNull(next.getAndIncrement()) ?: break
                ensureActive()
                if (portOpen(host, XTOK_PORT, 450)) {
                    val base = HttpUrl.Builder().scheme("http").host(host).port(XTOK_PORT).build()
                    val name = try {
                        val hello = api.hello(base)
                        hello.name.take(40).ifBlank { "NAS" }.takeIf { hello.service == "xtok-nas" }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IOException) {
                        if (legacy(api, base)) "NAS（旧版服务端）" else null
                    }
                    if (name != null) found(FoundNas(base, name))
                }
                progress(done.incrementAndGet().toFloat() / hosts.size)
            }
        }
    }
}

private suspend fun legacy(api: NasApi, base: HttpUrl): Boolean = try {
    api.isLegacyService(base)
} catch (_: IOException) {
    false
}

private const val SCAN_WORKERS = 48

/** The phone's own IPv4 on Wi-Fi or Ethernet. Mobile data and VPN interfaces are never scanned. */
internal fun lanHosts(context: Context): List<String> {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    val network = manager.allNetworks.firstOrNull { candidate ->
        val caps = manager.getNetworkCapabilities(candidate)
        caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    } ?: return emptyList()
    return manager.getLinkProperties(network)?.linkAddresses.orEmpty().firstNotNullOfOrNull { link ->
        val address = link.address as? Inet4Address ?: return@firstNotNullOfOrNull null
        lanCandidates(address.hostAddress.orEmpty(), link.prefixLength).ifEmpty { null }
    }.orEmpty()
}

/** Plain words for a failed sign-in or listing. The server's own text may contain paths or account names. */
internal fun connectionFailure(error: Throwable, protocol: NasProtocol): String {
    val detail = generateSequence(error) { it.cause }.take(6).joinToString(" ") { it.message.orEmpty() }
    return when {
        "LOGON_FAILURE" in detail || "WRONG_PASSWORD" in detail || "认证失败" in detail || "登录失败" in detail ->
            "账号或密码不对。如果它和其他服务的账号不同，请单独设置"
        "ACCOUNT_LOCKED" in detail || "ACCOUNT_DISABLED" in detail -> "这个账号被锁定或停用，请在 NAS 上检查"
        "BAD_NETWORK_NAME" in detail -> "没有这个共享文件夹，请检查名称"
        "ACCESS_DENIED" in detail -> "这个账号没有访问权限，请在 NAS 上授权"
        "NAME_NOT_FOUND" in detail || "PATH_NOT_FOUND" in detail || "（404）" in detail -> "目录不存在，请检查路径"
        "共享名" in detail -> "请填写共享文件夹的名称"
        protocol == NasProtocol.SMB && error !is IOException -> "SMB 连接失败，请确认 NAS 开启了 SMB2 或更高版本"
        else -> nasFailure(generateSequence(error) { it.cause }.take(6).firstOrNull { it is IOException } ?: error)
    }
}
