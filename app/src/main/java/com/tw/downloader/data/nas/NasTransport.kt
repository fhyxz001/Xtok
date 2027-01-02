package com.tw.downloader.data.nas

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy

/** A protocol error on purpose: OkHttp does not try those again over another route. */
internal class CleartextException : ProtocolException("外网地址必须使用 HTTPS，账号和密码没有发送。NAS 在家里时请直接填局域网 IP")

/** A name can have public and private addresses. Without TLS only the private ones are used for the NAS itself. */
internal class HomeDns(private val conn: NasConnection, private val system: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val found = system.lookup(hostname)
        if (conn.useTls || !hostname.equals(conn.host.trim().trim('[', ']'), ignoreCase = true)) return found
        return found.filter { isHomeAddress(it) }.ifEmpty { throw CleartextException() }
    }
}

/**
 * Runs as a network interceptor: the connection exists, nothing has been sent, and the real address is known.
 * An HTTP proxy would read an unencrypted password too, so only direct connections to the home network pass.
 */
internal fun cleartextGuard(applies: (HttpUrl) -> Boolean) = Interceptor { chain ->
    val request = chain.request()
    if (!request.url.isHttps && applies(request.url)) {
        val route = chain.connection()?.route()
        if (route == null || route.proxy.type() != Proxy.Type.DIRECT || !isHomeAddress(route.socketAddress.address)) {
            throw CleartextException()
        }
    }
    chain.proceed(request)
}

/** Every client that may carry the account of [conn]. Redirects to other hosts never get it and are not restricted. */
internal fun OkHttpClient.Builder.protect(conn: NasConnection): OkHttpClient.Builder =
    proxySelector(LanDirectSelector()).dns(HomeDns(conn)).addNetworkInterceptor(cleartextGuard { NasUrls.isSameOrigin(conn, it) })

/** SMB has no TLS. Returns the name to dial, or the private address when the name also has a public one. Blocking. */
internal fun homeHost(host: String): String {
    val name = host.trim().trim('[', ']')
    val found = InetAddress.getAllByName(name)
    val home = found.filter { isHomeAddress(it) }
    if (home.isEmpty()) throw CleartextException()
    return if (home.size == found.size) name else home.first().hostAddress.orEmpty()
}

/** For the platform's media reader, which opens the address itself and takes no interceptor. Blocking. */
internal fun NasConnection.requireSafeTransport() {
    if (!useTls) homeHost(host)
}
