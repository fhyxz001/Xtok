package com.tw.downloader.data.repository

import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.SourceLinks
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import kotlin.math.roundToLong

internal enum class DiscoverySource(val label: String, val terms: String = "") {
    PEKTINO("Pektino"),
    TWI_IDOL("TwiIdol", "https://www.twiidol.com/zh-cn/terms"),
    TWI_CLIP("TwiClip", "https://twiclip.app/terms.html"),
    SFM_COMPILE("SFMCompile", "https://sfmcompile.club/"),
}

internal data class DiscoverySelection(
    val source: DiscoverySource = DiscoverySource.PEKTINO,
    val idol: IdolBoard = IdolBoard.WEEK,
    val clips: ClipBoard = ClipBoard.DAY,
    val sort: ClipSort = ClipSort.RANK,
    val sfm: SfmCompileBoard = SfmCompileBoard.LATEST,
)

internal enum class IdolBoard(
    val label: String,
    val metric: String,
    val range: String,
    val isHistory: Boolean = false,
    val isRandom: Boolean = false,
) {
    DAY("日榜", "downloads", "24h"),
    WEEK("周榜", "downloads", "1w"),
    MONTH("月榜", "downloads", "1m"),
    YEAR("年榜", "downloads", "1y"),
    WEEK_LIKES("周赞", "likes", "1w"),
    MONTH_LIKES("月赞", "likes", "1m"),
    YEAR_LIKES("年赞", "likes", "1y"),
    LATEST("最新", "", "1y", isHistory = true),
    RANDOM("随机", "", "1y", isHistory = true, isRandom = true),
    ;

    val webUrl: String
        get() = if (isHistory) {
            "https://www.twiidol.com/zh-cn"
        } else {
            "https://www.twiidol.com/zh-cn/ranking?metric=$metric&range=$range"
        }

    fun apiUrl(limit: Int = 30, cursor: String? = null, seed: String? = null): String {
        val safeLimit = limit.coerceIn(1, 100)
        return buildString {
            if (isHistory) {
                append("https://www.twiidol.com/api/history?range=$range&limit=$safeLimit")
                if (isRandom) {
                    append("&random=1&seed=")
                    append(URLEncoder.encode(seed?.takeIf { it.isNotBlank() } ?: "1", "UTF-8"))
                } else if (!cursor.isNullOrBlank()) {
                    append("&cursor=")
                    append(URLEncoder.encode(cursor, "UTF-8"))
                }
            } else {
                append("https://www.twiidol.com/api/ranking?range=$range&limit=$safeLimit&metric=$metric")
                if (!cursor.isNullOrBlank()) {
                    append("&cursor=")
                    append(URLEncoder.encode(cursor, "UTF-8"))
                }
            }
        }
    }
}

internal enum class ClipSort(val label: String, val code: String) {
    RANK("默认", "rank"),
    LIKES("点赞最多", "likes"),
    VIEWS("播放最多", "views"),
    DURATION("时长最长", "duration"),
    RECENT("最近添加", "recent"),
}

internal enum class ClipBoard(
    val label: String,
    val code: String,
    val pageSize: Int = 40,
    val supportsSort: Boolean = true,
) {
    HEAT("热门", "heat", supportsSort = false),
    DAY("日榜", "1d"),
    WEEK("周榜", "7d"),
    MONTH("月榜", "30d"),
    NEWEST("最新", "newest", pageSize = 20, supportsSort = false),
    ALL("全部", "all"),
    ;

    val url: String
        get() = if (code == "heat") "https://twiclip.app/" else "https://twiclip.app/?view=$code"

    fun effectiveSort(sort: ClipSort): ClipSort = if (supportsSort) sort else ClipSort.RANK

    fun apiUrl(offset: Int, sort: ClipSort = ClipSort.RANK): String {
        val s = effectiveSort(sort)
        return "https://twiclip.app/api/clips?board=$code&sort=${s.code}&offset=$offset&likes=0"
    }
}

internal data class IdolPage(val items: List<MediaItem>, val nextCursor: String?)

internal data class RankedClip(
    val id: String,
    val clipId: String,
    val rank: Int,
    val title: String,
    val author: String,
    val authorUrl: String,
    val thumbnail: String,
    val videoUrl: String,
    val detailUrl: String,
    val tweetUrl: String,
    val urlCd: String,
    val duration: Long?,
    val views: Long?,
    val likes: Long?,
    val estimated: Boolean,
) {
    fun toMediaItem(): MediaItem = MediaItem(
        id = id,
        url = videoUrl,
        thumbnail = thumbnail,
        title = title.ifBlank { if (author.isNotBlank()) "@$author" else "TwiClip #$rank" },
        duration = duration,
        favorite = likes,
        pv = views,
        tweetUrl = tweetUrl,
        tweetAccount = author,
        authorUrl = authorUrl,
        urlCd = urlCd,
    )
}

internal data class ClipPage(val items: List<RankedClip>, val nextOffset: Int?)

private val clipIdPattern = Regex("[A-Za-z0-9_-]{4,128}")
private val pektinoClip = Regex("pektino-([A-Za-z0-9_-]{6,32})")
private val mediaPrefixClip = Regex("(?:twixive|cosxive)-(\\d{10,25})")
private val xPrefixClip = Regex("x-(\\d{10,25})(?:-(\\d+))?")
private val tweetPath = Regex("/(?:i/web|i|[A-Za-z0-9_]{1,15})/status/(\\d{1,25})(?:/.*)?")
private val profilePath = Regex("/([A-Za-z0-9_]{1,30})(?:/.*)?")
private val handlePattern = Regex("[A-Za-z0-9_]{1,30}")
private val captionHandlePrefix = Regex("^@[A-Za-z0-9_]{1,30}(?:\\s*·\\s*|\\s+|$)")
private val fsUnsafe = Regex("[^A-Za-z0-9_-]")
private val reservedXPaths = setOf(
    "i", "intent", "home", "share", "search", "hashtag", "explore",
    "messages", "settings", "notifications", "compose", "login", "signup",
)

private fun JsonObject.text(name: String): String =
    (get(name) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.trim().orEmpty()

private fun JsonObject.count(name: String): Long? =
    text(name).removePrefix("≈").replace(",", "").trim().toLongOrNull()?.takeIf { it >= 0 }

private fun JsonObject.epochMs(name: String): Long? =
    (get(name) as? JsonPrimitive)?.takeUnless { it is JsonNull }?.let {
        it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull()
    }?.takeIf { it > 0L }

private fun String.trustedUrl(vararg hosts: String): HttpUrl? =
    takeIf { it.length <= 4096 }?.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.host.lowercase() in hosts && it.port == 443 &&
            it.username.isEmpty() && it.password.isEmpty()
    }

private fun String.cleanHandle(): String =
    removePrefix("@").trim().takeIf {
        it.isNotEmpty() && it.lowercase() !in reservedXPaths && handlePattern.matches(it)
    }.orEmpty()

internal fun parseTrustedXPost(rawUrl: String): SourceLinks {
    val parsed = rawUrl.trustedUrl("x.com", "www.x.com", "mobile.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com")
        ?: return SourceLinks()
    val path = parsed.encodedPath
    if (!tweetPath.matches(path)) return SourceLinks()
    val handle = profilePath.matchEntire(path)?.groupValues?.get(1)?.cleanHandle().orEmpty()
    val authorUrl = if (handle.isNotEmpty()) "https://x.com/$handle" else ""
    return SourceLinks(tweetUrl = parsed.toString(), tweetAccount = handle, authorUrl = authorUrl)
}

private fun extractClipIdentity(clip: String): Pair<String, String> {
    pektinoClip.matchEntire(clip)?.let { match ->
        val safeId = "twiclip_$clip".replace(fsUnsafe, "_").take(100)
        return safeId to match.groupValues[1]
    }
    mediaPrefixClip.matchEntire(clip)?.let { match ->
        return match.groupValues[1] to ""
    }
    xPrefixClip.matchEntire(clip)?.let { match ->
        val tweetId = match.groupValues[1]
        val suffix = match.groupValues[2]
        val id = if (suffix.isNotEmpty() && suffix != "1") "${tweetId}_$suffix" else tweetId
        return id to ""
    }
    return "twiclip_$clip".replace(fsUnsafe, "_").take(100) to ""
}

internal fun parseClipPage(raw: String, board: ClipBoard, offset: Int): ClipPage {
    val body = Json.parseToJsonElement(raw) as? JsonObject
    val rows = body?.get("items") as? JsonArray ?: throw IOException("TwiClip 榜单格式已变更")
    val clips = rows.mapIndexedNotNull { index, element ->
        val row = element as? JsonObject ?: return@mapIndexedNotNull null
        val clip = row.text("id").takeIf(clipIdPattern::matches) ?: return@mapIndexedNotNull null
        val (id, urlCd) = extractClipIdentity(clip)
        val rank = row.text("rank").toIntOrNull()?.takeIf { it > 0 } ?: (offset + index + 1)
        val rawAuthor = row.text("author").cleanHandle()
        val pageLinks = parseTrustedXPost(row.text("page"))
        val author = rawAuthor.ifEmpty { pageLinks.tweetAccount }
        val authorUrl = if (author.isNotEmpty()) "https://x.com/$author" else ""
        val rawCaption = row.text("caption").take(500)
        val title = if (author.isNotEmpty() && rawCaption.isNotEmpty()) {
            captionHandlePrefix.replace(rawCaption, "").trim().ifEmpty { "@$author" }
        } else {
            rawCaption
        }
        RankedClip(
            id = id,
            clipId = clip,
            rank = rank,
            title = title,
            author = author,
            authorUrl = authorUrl,
            thumbnail = "https://twiclip.app/media/cover/$clip",
            videoUrl = "https://twiclip.app/media/video/$clip",
            detailUrl = "${board.url}${if ('?' in board.url) "&" else "?"}clip=$clip&position=$rank",
            tweetUrl = pageLinks.tweetUrl,
            urlCd = urlCd,
            duration = row.text("duration_seconds").toDoubleOrNull()
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?.roundToLong()?.coerceAtLeast(1L),
            views = row.count("views"),
            likes = row.count("likes"),
            estimated = row.count("estimated_likes") != null || row.text("likes").startsWith('≈'),
        )
    }.distinctBy { it.id }
    if (rows.isNotEmpty() && clips.isEmpty()) throw IOException("TwiClip 未返回有效条目")
    // The endpoint counts raw ranks, not the number left after deduplication.
    val next = offset + rows.size
    val total = body.count("total") ?: Long.MAX_VALUE
    return ClipPage(
        items = clips,
        nextOffset = next.takeIf { rows.isNotEmpty() && rows.size >= board.pageSize && next < total },
    )
}

internal fun parseIdolPage(raw: String): IdolPage {
    val body = Json.parseToJsonElement(raw) as? JsonObject
    val rows = body?.get("items") as? JsonArray ?: throw IOException("TwiIdol 列表格式已变更")
    val items = rows.mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val video = row.text("bestVideoUrl").trustedUrl("video.twimg.com")
            ?.takeIf { it.encodedPath.endsWith(".mp4", ignoreCase = true) }
            ?: return@mapNotNull null
        val tweetId = row.text("tweetId").ifEmpty { row.text("mediaKey") }
            .takeIf { it.length in 10..25 && it.all(Char::isDigit) }
            ?: return@mapNotNull null
        val handle = row.text("userName").cleanHandle()
        val displayName = row.text("userDisplayName").take(200)
        val title = displayName.ifEmpty { if (handle.isNotEmpty()) "@$handle" else tweetId }
        val thumb = row.text("thumbnailUrl").trustedUrl("pbs.twimg.com", "www.twiidol.com")?.toString().orEmpty()
        // Never spoof site updatedAt as the tweet's postedAt.
        val postedAt = row.text("createdAt").ifEmpty {
            row.epochMs("ts")?.let { ms ->
                val sec = if (ms > 100_000_000_000L) ms / 1000L else ms
                runCatching { Instant.ofEpochSecond(sec).toString() }.getOrDefault("")
            }.orEmpty()
        }
        MediaItem(
            id = tweetId,
            url = video.toString(),
            thumbnail = thumb,
            title = title,
            duration = null,
            pv = null,
            favorite = null,
            postedAt = postedAt,
            tweetUrl = "https://x.com/i/web/status/$tweetId",
            tweetAccount = handle,
            authorUrl = if (handle.isNotEmpty()) "https://x.com/$handle" else "",
        )
    }.distinctBy { it.id }
    val nextCursor = (body["nextCursor"] as? JsonPrimitive)
        ?.takeUnless { it is JsonNull }
        ?.contentOrNull?.trim()
        ?.takeIf { it.isNotEmpty() && items.isNotEmpty() }
    return IdolPage(items = items, nextCursor = nextCursor)
}

// ── SFMCompile ──

internal enum class SfmCompileBoard(val label: String, val path: String) {
    LATEST("最新", ""),
    ;

    val webUrl: String
        get() = "https://sfmcompile.club/$path"

    fun pageUrl(page: Int = 1): String {
        val safePage = page.coerceAtLeast(1)
        return if (safePage <= 1) "https://sfmcompile.club/$path" else "https://sfmcompile.club/${path}page/$safePage/"
    }
}

internal data class SfmCompilePage(val items: List<MediaItem>, val nextPage: Int?)

private val sfmArticleSplit = Regex("<article\\b", RegexOption.IGNORE_CASE)
private val sfmMp4Pattern = Regex("""https?://sfmcompile\.club/wp-content/uploads/[^\s"'<>]+\.mp4""", RegexOption.IGNORE_CASE)
private val sfmPosterPattern = Regex("""poster=["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
private val sfmTitleLinkPattern = Regex("""<a[^>]+href=["'](https://sfmcompile\.club/([a-z0-9-]+)/)["'][^>]*>([^<]{2,200})</a>""", RegexOption.IGNORE_CASE)

internal fun parseSfmCompileHtml(raw: String, page: Int): SfmCompilePage {
    val chunks = sfmArticleSplit.split(raw).drop(1)
    val items = chunks.mapNotNull { chunk ->
        val endIdx = chunk.indexOf("</article>", ignoreCase = true)
        val block = if (endIdx >= 0) chunk.substring(0, endIdx) else chunk
        val videoUrl = sfmMp4Pattern.find(block)?.value?.replaceFirst("http://", "https://")
            ?: return@mapNotNull null
        val linkMatch = sfmTitleLinkPattern.find(block)
        val detailUrl = linkMatch?.groupValues?.get(1) ?: videoUrl
        val slug = linkMatch?.groupValues?.get(2)
            ?: videoUrl.substringAfterLast('/').substringBeforeLast('.').ifEmpty { return@mapNotNull null }
        val title = linkMatch?.groupValues?.get(3)?.trim()?.decodeHtmlBasic().orEmpty().ifEmpty { slug }
        val thumb = sfmPosterPattern.find(block)?.groupValues?.get(1)?.replaceFirst("http://", "https://").orEmpty()
        MediaItem(
            id = "sfmcompile_$slug".replace(fsUnsafe, "_").take(100),
            url = videoUrl,
            thumbnail = thumb,
            title = title.take(200),
            duration = null,
            pv = null,
            favorite = null,
            postedAt = "",
            tweetUrl = detailUrl,
            tweetAccount = "",
            authorUrl = "",
        )
    }.distinctBy { it.id }
    val nextPage = (page + 1).takeIf { items.isNotEmpty() }
    return SfmCompilePage(items = items, nextPage = nextPage)
}

private fun String.decodeHtmlBasic(): String =
    replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#039;", "'").replace("&#39;", "'")
