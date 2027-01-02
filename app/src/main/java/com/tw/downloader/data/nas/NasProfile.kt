package com.tw.downloader.data.nas

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * "My NAS": one address and one account, reused by every connection in [linked].
 * Connections stay complete on their own, so browsing, playback and uploads need no knowledge of this.
 */
@Serializable
internal data class NasProfile(
    val host: String = "",
    val username: String = "",
    @Transient val password: String = "",
    val passwordSaved: Boolean = false,
    /** IDs of the connections that follow [host]. */
    val linked: Set<String> = emptySet(),
    /** The subset that also uses the shared account. Editing one on its own removes it from here. */
    val shared: Set<String> = emptySet(),
    /** See [NasConnection.locked]. */
    @Transient val locked: Boolean = false,
    /** Retain a custom port and HTTPS even when only file services are configured. */
    val address: String = "",
) {
    override fun toString() = "NasProfile(linked=${linked.size})"
}

internal fun NasProfile.binding() = "xtok-nas-profile:v1:$host\u0000$username"

internal fun List<NasConnection>.linkedTo(profile: NasProfile, protocol: NasProtocol): NasConnection? =
    firstOrNull { it.id in profile.linked && it.protocol == protocol }

/**
 * Adopt connections that were typed in one by one. Nothing in them changes: the profile only records
 * which of them already share an address and an account.
 */
internal fun adoptConnections(connections: List<NasConnection>, serviceHost: String): NasProfile {
    val host = serviceHost.trim().ifEmpty {
        connections.map { it.host.trim() }.filter(::isLanHost).groupingBy { it.lowercase() }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
    }
    if (host.isEmpty()) return NasProfile()
    val linked = connections.filter { it.host.trim().equals(host, ignoreCase = true) }
    val account = linked.filter { it.username.isNotEmpty() && !it.needsPassword }
        .groupBy { it.username to it.password }.maxByOrNull { it.value.size }
    return NasProfile(
        host = host, username = account?.key?.first.orEmpty(), password = account?.key?.second.orEmpty(),
        passwordSaved = !account?.key?.second.isNullOrEmpty() && account?.value.orEmpty().all { it.rememberPassword },
        linked = linked.mapTo(linkedSetOf()) { it.id }, shared = account?.value.orEmpty().mapTo(linkedSetOf()) { it.id },
    )
}

/** Every linked connection follows, and keeps its history, offline copies, index, pins and archive target. */
internal fun List<NasConnection>.moveLinked(profile: NasProfile, next: String): List<NasConnection> {
    check(!profile.locked && none { it.id in profile.linked && it.locked })
    return map { if (it.id in profile.linked && it.host != next) it.movedTo(next) else it }
}

internal fun NasConnection.usingAccount(profile: NasProfile): NasConnection {
    check(!locked && !profile.locked)
    return copy(username = profile.username, password = profile.password, passwordRequired = profile.password.isNotEmpty())
}

/** Ports and paths come from the NAS when it knows them, otherwise from the usual defaults. */
internal fun defaultConnection(
    protocol: NasProtocol, profile: NasProfile, name: String, hint: NasServiceHint?, port: Int, tls: Boolean, stamp: Long,
): NasConnection {
    val base = hint?.basePath.orEmpty().trim().replace('\\', '/').trim('/')
    return NasConnection(
        id = "nas_${stamp}_${protocol.name.lowercase()}",
        name = "${name.ifBlank { "我的 NAS" }} · ${protocol.label}",
        protocol = protocol, host = profile.host, port = port, useTls = tls && protocol != NasProtocol.SMB,
        basePath = if (protocol == NasProtocol.SMB) listOf(hint?.share.orEmpty().trim().trim('/'), base)
            .filter { it.isNotEmpty() }.joinToString("/") else base,
        username = profile.username, password = profile.password,
        rememberPassword = true, passwordRequired = profile.password.isNotEmpty(),
    )
}
