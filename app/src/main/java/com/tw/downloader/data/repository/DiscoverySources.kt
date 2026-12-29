package com.tw.downloader.data.repository

import com.tw.downloader.data.model.MediaItem
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import kotlin.math.roundToLong

internal enum class DiscoverySource(val label: String, val terms: String = "") {
    PEKTINO("Pektino"),
    TWI_IDOL("TwiIdol", "https://www.twiidol.com/zh-cn/terms"),
    TWI_CLIP("TwiClip", "https://twiclip.app/terms.html"),
    COS_XIVE("CosXive", "https://cosxive.net/terms"),
}

internal enum class IdolBoard(val label: String, metric: String, range: String) {
    WEEK("周点赞", "likes", "1w"), MONTH("月点赞", "likes", "1m"),
    YEAR("年点赞", "likes", "1y"), DOWNLOADS("月下载", "downloads", "1m");

    val url = "https://www.twiidol.com/zh-cn/ranking?metric=$metric&range=$range"
}

internal enum class ClipBoard(val label: String, val code: String) {
    DAY("日榜", "1d"), WEEK("周榜", "7d"), MONTH("月榜", "30d"), ALL("全部", "all");

    val url get() = "https://twiclip.app/?view=$code"
    fun apiUrl(offset: Int) = "https://twiclip.app/api/clips?board=$code&sort=rank&offset=$offset"
}

// A link to an original-site dialog is not a playable MediaItem. Never index, preview or download it.
internal data class RankedClip(
    val id: String, val rank: Int, val title: String, val author: String, val thumbnail: String,
    val detailUrl: String, val tweetUrl: String, val duration: Long?, val views: Long?,
    val likes: Long?, val estimated: Boolean,
)

internal data class ClipPage(val items: List<RankedClip>, val nextOffset: Int?)

private val clipIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
private val tweetClip = Regex("(?:twixive|cosxive|x)-(\\d{1,20})(?:-\\d+)?")
private val tweetPath = Regex("/(?:i/web|[A-Za-z0-9_]{1,15})/status/(\\d{1,20})/?")
private val captionId = Regex("X\\s*·\\s*(\\d{15,20})\\b")
private val handlePattern = Regex("[A-Za-z0-9_]{1,15}")
private val idolPath = Regex("/zh-cn/idol/([A-Za-z0-9_]{1,15})/?")

private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
private fun JsonObject.count(name: String) = text(name).removePrefix("≈").replace(",", "").trim()
    .toLongOrNull()?.takeIf { it >= 0 }

private fun String.trustedUrl(vararg hosts: String): HttpUrl? = takeIf { it.length <= 4096 }
    ?.toHttpUrlOrNull()?.takeIf { it.isHttps && it.host in hosts && it.port == 443 &&
        it.username.isEmpty() && it.password.isEmpty() }

private fun String.tweetId() = trustedUrl("x.com", "twitter.com")?.let {
    tweetPath.matchEntire(it.encodedPath)?.groupValues?.get(1)
}

internal fun parseClipPage(raw: String, board: ClipBoard, offset: Int): ClipPage {
    val body = Json.parseToJsonElement(raw) as? JsonObject
    val rows = body?.get("items") as? JsonArray ?: throw IOException("TwiClip 榜单格式已变更")
    val clips = rows.mapIndexedNotNull { index, element ->
        val row = element as? JsonObject ?: return@mapIndexedNotNull null
        val clip = row.text("id").takeIf(clipIdPattern::matches) ?: return@mapIndexedNotNull null
        val rank = row.text("rank").toIntOrNull()?.takeIf { it > 0 } ?: (offset + index + 1)
        val title = row.text("caption").take(500)
        val tweet = tweetClip.matchEntire(clip)?.groupValues?.get(1) ?: row.text("page").tweetId()
            ?: captionId.find(title)?.groupValues?.get(1)
        RankedClip(
            id = tweet ?: "twiclip:$clip", rank = rank, title = title,
            author = row.text("author").removePrefix("@").takeIf(handlePattern::matches).orEmpty(),
            thumbnail = "https://twiclip.app/media/cover/$clip",
            detailUrl = "${board.url}&clip=$clip&position=$rank",
            tweetUrl = tweet?.let { "https://x.com/i/web/status/$it" }.orEmpty(),
            duration = row.text("duration_seconds").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
                ?.roundToLong()?.coerceAtLeast(1),
            views = row.count("views"), likes = row.count("likes"),
            estimated = row.count("estimated_likes") != null || row.text("likes").startsWith('≈'),
        )
    }.distinctBy { it.id }
    if (rows.isNotEmpty() && clips.isEmpty()) throw IOException("TwiClip 未返回有效条目")
    // The endpoint counts raw ranks, not the number left after cross-provider deduplication.
    val next = offset + rows.size
    return ClipPage(clips, next.takeIf { rows.size >= 40 && next < (body.count("total") ?: Long.MAX_VALUE) })
}

/** Only the visible ranking page's article links are read, never the site's private API or frames. */
internal const val IDOL_ARTICLES = """
(function () {
  return Array.from(document.querySelectorAll('article')).slice(0, 300).map(function (card) {
    const links = Array.from(card.querySelectorAll('a[href]')).map(a => a.href);
    const media = card.querySelector('video');
    const source = card.querySelector('video source[src]');
    const image = card.querySelector('img');
    return {
      video: links.find(h => h.startsWith('https://video.twimg.com/') && /\.mp4(?:[?#]|$)/i.test(h)) ||
        (media && (media.currentSrc || media.src)) || (source && source.src) || '',
      tweet: links.find(h => h.startsWith('https://x.com/') && h.includes('/status/')) || '',
      author: links.find(h => h.startsWith('https://www.twiidol.com/zh-cn/idol/')) || '',
      image: image ? (image.currentSrc || image.src) : ''
    };
  });
})()
"""

internal fun parseIdolArticles(raw: String): List<MediaItem> {
    val rows = Json.parseToJsonElement(raw) as? JsonArray ?: return emptyList()
    return rows.take(300).mapNotNull { element ->
        val row = element as? JsonObject ?: return@mapNotNull null
        val video = row.text("video").trustedUrl("video.twimg.com")
            ?.takeIf { it.encodedPath.endsWith(".mp4", ignoreCase = true) } ?: return@mapNotNull null
        val tweet = row.text("tweet").tweetId() ?: return@mapNotNull null
        val handle = row.text("author").trustedUrl("www.twiidol.com")?.let {
            idolPath.matchEntire(it.encodedPath)?.groupValues?.get(1)
        }.orEmpty()
        val image = row.text("image").trustedUrl("pbs.twimg.com", "www.twiidol.com")
        MediaItem(
            id = tweet, url = video.toString(), thumbnail = image?.toString().orEmpty(),
            tweetUrl = "https://x.com/i/web/status/$tweet", tweetAccount = handle,
            authorUrl = if (handle.isEmpty()) "" else "https://www.twiidol.com/zh-cn/idol/$handle",
        )
    }.distinctBy { it.id }
}
