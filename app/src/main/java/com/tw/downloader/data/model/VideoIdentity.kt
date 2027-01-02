package com.tw.downloader.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest

/**
 * IDs and address rules shared with the NAS and ArkXtok (XTOK_API.md, section 3).
 * The same video must get the same ID everywhere, or "already on the NAS" and sync stop matching.
 */
internal const val PEKTINO = "pektino"
internal const val TWI_IDOL = "twiidol"
internal const val TWI_CLIP = "twiclip"
internal const val SFM_COMPILE = "sfmcompile"

internal val videoIdPattern = Regex("[A-Za-z0-9_-]{1,100}")
internal val clipIdPattern = Regex("[A-Za-z0-9_-]{4,128}")

private val idUnsafe = Regex("[^A-Za-z0-9_-]")
private val mediaPrefixClip = Regex("(?:twixive|cosxive)-(\\d{10,25})")
private val xPrefixClip = Regex("x-(\\d{10,25})(?:-(\\d+))?")
private val clipVideoPath = Regex("/media/video/([A-Za-z0-9_-]{4,128})")
private val pektinoHosts = setOf("pektino.com", "www.pektino.com")
private const val TWEET_MEDIA_HOST = "video.twimg.com"
private const val MAX_ADDRESS = 4096
/** What the NAS accepts as url_cd. Aliases taken from an old ID may contain anything and stay on the phone. */
private val urlCdPattern = Regex("[A-Za-z0-9_-]{1,64}")

/** One underscore per unsafe character: merging or trimming them would change the ID. */
private fun safeVideoId(raw: String) = raw.replace(idUnsafe, "_").take(100)

/** A long number in the path, or else the file name. Empty when the address is not a strict one. */
private fun addressName(url: String): String = try {
    val path = URI(url).path.orEmpty().trim('/')
    path.split('/').firstOrNull { part -> part.length >= 15 && part.all { it.isDigit() } }
        ?: path.substringAfterLast('/').substringBeforeLast('.')
} catch (_: URISyntaxException) {
    ""
}

private fun addressDigest(url: String): String =
    MessageDigest.getInstance("MD5").digest(url.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

/** Pektino: the site's own ID (empty or 0 means none), then url_cd, which are both made safe. */
private fun pektinoName(rawId: String, urlCd: String): String = rawId.trim().takeUnless { it == "0" }.orEmpty().ifEmpty { urlCd }

/**
 * Without an ID of its own a video is named after its address, exactly as the site wrote it. A file name that is
 * not allowed is not replaced character by character: every Chinese name would end up as the same row of "_".
 */
internal fun pektinoVideoId(rawId: String, urlCd: String, url: String): String {
    val own = pektinoName(rawId, urlCd)
    if (own.isNotEmpty()) return safeVideoId(own)
    return addressName(url).takeIf { videoIdPattern.matches(it) } ?: addressDigest(url)
}

/** The ID that versions before api_level 2 used. Kept as the alias, so their likes, history and downloads still match. */
internal fun formerPektinoId(rawId: String, urlCd: String, url: String): String =
    pektinoName(rawId, urlCd).ifEmpty { addressName(url) }.ifEmpty { addressDigest(url) }

/**
 * A saved entry with an ID that is no longer allowed gets the current one. The old ID moves to [VideoEntry.urlCd],
 * which is the alias every lookup already knows; [VideoEntry.likeKey] and with it all stored keys stay the same.
 */
internal fun VideoEntry.withCurrentId(): VideoEntry {
    if (isLocal || isNas || id.isBlank() || videoIdPattern.matches(id) || id.startsWith("xtok-nas:")) return this
    return copy(id = if (id == addressName(src)) addressDigest(src) else safeVideoId(id), urlCd = urlCd.ifBlank { id })
}

internal fun clipVideoId(clip: String): String {
    mediaPrefixClip.matchEntire(clip)?.let { return it.groupValues[1] }
    xPrefixClip.matchEntire(clip)?.let { match ->
        val (tweetId, part) = match.destructured
        return if (part.isNotEmpty() && part != "1") "${tweetId}_$part" else tweetId
    }
    return safeVideoId("twiclip_$clip")
}

internal fun slugVideoId(slug: String): String = safeVideoId("sfmcompile_$slug")

/** The first hop only. The NAS checks the address again on every redirect. */
internal fun sourceAccepts(source: String, address: String): Boolean {
    if (address.length > MAX_ADDRESS || address.any { it.isWhitespace() || it == '\\' }) return false
    val url = address.toHttpUrlOrNull() ?: return false
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.fragment != null) return false
    val mp4 = url.encodedPath.endsWith(".mp4", ignoreCase = true)
    return when (source) {
        PEKTINO -> mp4 && (url.host == TWEET_MEDIA_HOST || url.host in pektinoHosts)
        TWI_IDOL -> mp4 && url.host == TWEET_MEDIA_HOST
        TWI_CLIP -> url.host == "twiclip.app" && clipVideoPath.matches(url.encodedPath)
        SFM_COMPILE -> mp4 && url.host == "sfmcompile.club" && url.encodedPath.startsWith("/wp-content/uploads/")
        else -> false
    }
}

private val tlsHosts = listOf("pektino.com", "twiidol.com", "twiclip.app", "sfmcompile.club", "twimg.com")

/** Cleartext to the public sources is switched off in network_security_config; old links may still use it. */
internal fun secureMediaUrl(address: String): String {
    if (!address.startsWith("http://", ignoreCase = true)) return address
    val host = address.toHttpUrlOrNull()?.host ?: return address
    return if (tlsHosts.any { host == it || host.endsWith(".$it") }) "https://" + address.substring(7) else address
}

/** Likes and history saved by older versions have no source name, so derive it from the address. */
internal fun VideoEntry.sourceId(): String {
    if (provider.isNotEmpty()) return provider
    val url = src.toHttpUrlOrNull() ?: return ""
    return when {
        url.host == "twiclip.app" -> TWI_CLIP
        url.host == "sfmcompile.club" -> SFM_COMPILE
        url.host in pektinoHosts -> PEKTINO
        url.host != TWEET_MEDIA_HOST -> ""
        urlCd.isBlank() && tweetUrl.startsWith("https://x.com/i/web/status/") -> TWI_IDOL
        else -> PEKTINO
    }
}

/** A video as the NAS and other devices know it: submitted downloads and sync snapshots use this shape. */
@Serializable
internal data class NasVideo(
    @SerialName("request_id") val requestId: String = "",
    val source: String,
    @SerialName("video_id") val videoId: String,
    val title: String = "",
    val url: String,
    @SerialName("clip_id") val clipId: String = "",
    val thumbnail: String = "",
    val author: String = "",
    @SerialName("author_url") val authorUrl: String = "",
    @SerialName("source_url") val sourceUrl: String = "",
    @SerialName("url_cd") val urlCd: String = "",
    val duration: Long? = null,
    @SerialName("posted_at") val postedAt: String = "",
) {
    /** Nothing received from the network is played or saved unless a supported source could have produced it. */
    fun toEntry(): VideoEntry? {
        if (!videoIdPattern.matches(videoId) || !sourceAccepts(source, url)) return null
        fun web(text: String) = text.takeIf { it.length <= MAX_ADDRESS && it.toHttpUrlOrNull()?.isHttps == true }.orEmpty()
        return VideoEntry(
            id = videoId, src = url, poster = web(thumbnail), title = title.take(500),
            durationSec = duration?.takeIf { it > 0 }, postedAt = postedAt.take(64), tweetUrl = web(sourceUrl),
            tweetAccount = author.trim().trimStart('@').take(64), authorUrl = web(authorUrl), urlCd = urlCd.take(64),
            provider = source,
        )
    }
}

/** Null for local files, NAS files and anything the NAS would refuse to download. */
internal fun VideoEntry.nasVideo(): NasVideo? {
    val source = sourceId()
    if (isLocal || isNas || !videoIdPattern.matches(id) || !sourceAccepts(source, src)) return null
    val clip = if (source != TWI_CLIP) "" else clipVideoPath.matchEntire(src.toHttpUrlOrNull()?.encodedPath.orEmpty())
        ?.groupValues?.get(1).orEmpty()
    return NasVideo(
        source = source, videoId = id, title = title.take(300), url = src, clipId = clip,
        thumbnail = poster.takeIf { it.startsWith("https://") && it.length <= MAX_ADDRESS }.orEmpty(),
        author = tweetAccount.trim().trimStart('@').take(64), authorUrl = authorUrl.take(512),
        sourceUrl = tweetUrl.take(1024), urlCd = urlCd.takeIf { urlCdPattern.matches(it) }.orEmpty(), duration = durationSec, postedAt = postedAt.take(64),
    )
}
