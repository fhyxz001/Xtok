package com.tw.downloader.data.nas

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

internal const val XTOK_PORT = 2617

private fun octets(host: String): List<Int>? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    return parts.map { part ->
        // "010" is 10 to a person and 8 to some resolvers, so such an address is not accepted at all.
        if (part.isEmpty() || part.length > 3 || (part.length > 1 && part[0] == '0') || !part.all { it in '0'..'9' }) return null
        part.toInt().also { if (it > 255) return null }
    }
}

/** Private, link-local and loopback addresses. Cleartext and pairing links never go anywhere else. */
internal fun isLanHost(host: String): Boolean {
    val name = host.trim().trim('[', ']').lowercase()
    if (name == "localhost" || name == "::1") return true
    val (a, b) = octets(name) ?: return false
    return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
}

/** Addresses that are not reachable from the internet. 100.64.0.0/10 is what home VPNs such as Tailscale hand out. */
internal fun isHomeAddress(address: InetAddress?): Boolean {
    if (address == null) return false
    if (address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress) return true
    val bytes = address.address
    return if (bytes.size == 4) bytes[0].toInt() == 100 && (bytes[1].toInt() and 0xC0) == 0x40
    else (bytes[0].toInt() and 0xFE) == 0xFC
}

private val homeSuffixes = listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa")

/**
 * Whether file services may be used here without TLS. Judged from the text alone, before anything is looked up;
 * [HomeDns] and [cleartextGuard] check the real address again when the connection is made.
 */
internal fun allowsCleartext(host: String): Boolean {
    val name = host.trim().trim('[', ']').lowercase()
    octets(name)?.let { (a, b) -> return isLanHost(name) || (a == 100 && b in 64..127) }
    if (':' in name) return runCatching { isHomeAddress(InetAddress.getByName(name)) }.getOrDefault(false)
    return name.isNotEmpty() && ('.' !in name || homeSuffixes.any { name.endsWith(it) })
}

/** A credential belongs to one scheme, host and port. */
internal fun HttpUrl.sameOrigin(other: HttpUrl?): Boolean =
    other != null && scheme == other.scheme && host == other.host && port == other.port

/** One field accepts an IP, an IP with a port, or a full address. Bare HTTP is limited to the LAN. */
internal fun nasServiceAddress(input: String): HttpUrl? {
    val value = input.trim()
    val explicit = value.contains("://")
    val parsed = (if (explicit) value else "http://$value").toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.query != null ||
        parsed.fragment != null || parsed.encodedPath != "/") return null
    if (parsed.scheme == "http" && !isLanHost(parsed.host)) return null
    val hasPort = value.substringAfter("://").substringBefore('/').let { authority ->
        authority.substringAfterLast(']').contains(':')
    }
    return if (!explicit && !hasPort) parsed.newBuilder().port(XTOK_PORT).build() else parsed
}

/** Display every part of the origin before allowing an existing credential to move. */
internal fun HttpUrl.fullAddress(): String = "$scheme://${if (':' in host) "[$host]" else host}:$port"

/** What a person would type: the default scheme and port are left out. */
internal fun HttpUrl.shortAddress(): String = when {
    isHttps -> if (port == 443) "https://$host" else "https://$host:$port"
    port == XTOK_PORT -> host
    else -> "$host:$port"
}

/** A pairing QR code from the web console. Opening one only proposes an address; the user confirms it. */
internal data class PairLink(val host: String, val port: Int, val code: String, val tls: Boolean) {
    val address: HttpUrl get() = HttpUrl.Builder().scheme(if (tls) "https" else "http").host(host).port(port).build()
    override fun toString() = "PairLink(host=$host, port=$port, tls=$tls)"
}

internal fun isPairCode(text: String) = text.length == 6 && text.all { it in '0'..'9' }

internal fun parsePairLink(raw: String?): PairLink? {
    val text = raw?.trim().orEmpty()
    if (text.length > 512 || !text.startsWith("xtok://", ignoreCase = true)) return null
    // The custom scheme carries an ordinary authority and query, so the HTTP parser can validate it.
    val url = ("https://" + text.substring("xtok://".length)).toHttpUrlOrNull() ?: return null
    if (url.host != "pair" || url.port != 443 || url.encodedPath != "/" || url.username.isNotEmpty() ||
        url.password.isNotEmpty() || url.fragment != null) return null
    fun single(name: String) = url.queryParameterValues(name).singleOrNull()
    val host = single("h")?.trim().orEmpty()
    val port = single("p")?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val code = single("c")?.takeIf(::isPairCode) ?: return null
    val tls = single("tls") == "1"
    if (host.isEmpty() || host.any { it in "/@?#\\:" || it.isWhitespace() } || (!tls && !isLanHost(host))) return null
    return runCatching { PairLink(host, port, code, tls).also { it.address } }.getOrNull()
}

/** At most the phone's own /24. A wider subnet would take minutes and look like a port scan. */
internal fun lanCandidates(address: String, prefix: Int): List<String> {
    val own = octets(address) ?: return emptyList()
    if (!isLanHost(address) || own[0] == 127 || prefix !in 1..30) return emptyList()
    val size = 1 shl (32 - maxOf(prefix, 24))
    val first = own[3] / size * size
    return (first + 1 until first + size - 1).filter { it != own[3] }.map { "${own[0]}.${own[1]}.${own[2]}.$it" }
}

/** A phone proxy serves the public sources. It cannot reach the home NAS and must never see its credentials. */
internal class LanDirectSelector(private val proxy: Proxy? = null) : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> = when {
        uri?.host?.let(::isLanHost) != false -> listOf(Proxy.NO_PROXY)
        proxy != null -> listOf(proxy)
        else -> ProxySelector.getDefault()?.select(uri).orEmpty().ifEmpty { listOf(Proxy.NO_PROXY) }
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    override fun equals(other: Any?) = other is LanDirectSelector && other.proxy == proxy
    override fun hashCode() = proxy.hashCode()
}
