package com.tw.downloader.data.model

import kotlinx.serialization.Serializable

/**
 * Author follow/block relation matching reference project history.py.
 */
enum class AuthorRelation(val key: String) {
    NONE("none"),
    FOLLOW("follow"),
    BLOCK("block"),
    ;

    companion object {
        fun fromKey(key: String?): AuthorRelation =
            entries.firstOrNull { it.key == key } ?: NONE
    }
}

/**
 * Video history status matching reference project history.py.
 */
object VideoStatus {
    const val DOWNLOADED = "downloaded"
    const val DELETED = "deleted"
    const val IGNORED = "ignored"
}

/**
 * Channel tab definitions matching reference project app/config.py.
 * Ranking tabs use /api/media; Discover tabs use Next.js SSR HTML pages.
 */
enum class FeedRange(val code: String, val label: String, val isDiscover: Boolean) {
    FOR_YOU("personal", "推荐", true),
    DAILY("daily", "日榜", false),
    WEEKLY("weekly", "周榜", false),
    MONTHLY("monthly", "月榜", false),
    ALL("all", "总榜", false),
    TREASURE("treasure", "宝藏发掘", true),
    TRENDING("trending", "飙升", true),
    RANDOM("random", "随机", true),
    ;

    val apiParam: String
        get() = when (this) {
            DAILY -> "timely"
            WEEKLY -> "weekly"
            MONTHLY -> "monthly"
            ALL -> "all"
            else -> code
        }

    companion object {
        val rankingTabs = listOf(DAILY, WEEKLY, MONTHLY, ALL)
        val discoverTabs = listOf(TREASURE, TRENDING, RANDOM)
        /** Four visible discovery boards: recommendation, daily, weekly and curated treasure. */
        val visibleTabs = listOf(FOR_YOU, DAILY, WEEKLY, TREASURE)

        fun fromCode(code: String?): FeedRange =
            entries.firstOrNull { it.code == code } ?: DAILY
    }
}

/**
 * Categories from reference project WATERFALL_CATEGORIES.
 */
data class CategoryItem(val slug: String, val label: String)

val WATERFALL_CATEGORIES = listOf(
    CategoryItem("", "全部分类"),
    CategoryItem("beautiful-girl", "美少女"),
    CategoryItem("kyonyu", "巨乳"),
    CategoryItem("shaved", "白虎"),
    CategoryItem("anime", "动漫"),
    CategoryItem("lolita", "萝莉"),
    CategoryItem("gay", "Gay"),
)

internal const val DEFAULT_FEED_PAGE_SIZE = 30
val ALLOWED_PER_PAGE = listOf(10, 20, 30, 50, 100)

enum class WaterfallSort(val code: String, val label: String) {
    DEFAULT("default", "默认排序"),
    PV("pv", "播放最多"),
    FAVORITE("favorite", "收藏最多"),
    NEWEST("newest", "最新发布"),
    DURATION_DESC("duration_desc", "时长最长"),
    DURATION_ASC("duration_asc", "时长最短"),
    ;

    val serverSort: String
        get() = when (this) {
            PV -> "pv"
            FAVORITE -> "favorite"
            else -> ""
        }

    companion object {
        fun fromCode(code: String?): WaterfallSort =
            entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

enum class LocalSort(val code: String, val label: String) {
    TIME_DESC("time_desc", "最近更新"),
    TIME_ASC("time_asc", "最早更新"),
    NAME_ASC("name_asc", "名称 A-Z"),
    NAME_DESC("name_desc", "名称 Z-A"),
    SIZE_DESC("size_desc", "文件最大"),
    SIZE_ASC("size_asc", "文件最小"),
    LONGEST("longest", "时长从长到短"),
    SHORTEST("shortest", "时长从短到长"),
    LAST_PLAYED("last_played", "最近播放优先"),
}

@Serializable
data class MediaItem(
    val id: String,
    val url: String,
    val thumbnail: String = "",
    val title: String = "",
    val duration: Long? = null, // seconds
    val favorite: Long? = null,
    val pv: Long? = null,
    val commentCount: Long? = null,
    val postedAt: String = "",
    val fileSize: Long = -1L,
    val tweetUrl: String = "",
    val tweetAccount: String = "",
    val authorUrl: String = "",
    val urlCd: String = "",
    val downloaded: Boolean = false,
    val deletedBefore: Boolean = false,
    val ignored: Boolean = false,
    val authorRelation: AuthorRelation = AuthorRelation.NONE,
    val provider: String = "",
)

data class WaterfallPage(
    val items: List<MediaItem>,
    val page: Int,
    val perPage: Int,
    val hasNext: Boolean,
)

data class SourceLinks(
    val tweetUrl: String = "",
    val tweetAccount: String = "",
    val authorUrl: String = "",
)

data class LocalMediaItem(
    val id: String,
    val uri: String,
    val displayName: String,
    val title: String,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val durationSec: Long? = null,
    val coverPath: String? = null,
    val coverVersion: Long = 0L,
    val remoteThumbnail: String = "",
    val tweetUrl: String = "",
    val tweetAccount: String = "",
    val authorUrl: String = "",
    val urlCd: String = "",
    val postedAt: String = "",
    val authorRelation: AuthorRelation = AuthorRelation.NONE,
    val hasDownloadRecord: Boolean = false,
    val folder: String = "",
)

data class HistoryRecord(
    val id: String,
    val status: String,
    val title: String = "",
    val thumbnail: String = "",
    val url: String = "",
    val tweetUrl: String = "",
    val tweetAccount: String = "",
    val authorUrl: String = "",
    val urlCd: String = "",
    val filePath: String = "",
    val duration: Long? = null,
    val pv: Long? = null,
    val favorite: Long? = null,
    val postedAt: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
)

data class AuthorRecord(
    val handle: String,
    val displayHandle: String,
    val relation: String, // follow | block
    val note: String = "",
    val createdAt: String = "",
)

data class HistoryStats(
    val downloaded: Int = 0,
    val deleted: Int = 0,
    val ignored: Int = 0,
    val followedAuthors: Int = 0,
    val blockedAuthors: Int = 0,
)

data class ProbeResult(
    val ok: Boolean,
    val statusCode: Int? = null,
    val elapsedMs: Long = 0L,
    val itemCount: Int? = null,
    val error: String? = null,
)

/**
 * Unified slide model for immersive full-screen PlayerScreen.
 */
@Serializable
data class VideoEntry(
    val id: String = "",
    val src: String,
    val poster: String = "",
    val title: String = "",
    val pv: Long? = null,
    val favorite: Long? = null,
    val commentCount: Long? = null,
    val durationSec: Long? = null,
    val postedAt: String = "",
    val tweetUrl: String = "",
    val tweetAccount: String = "",
    val authorUrl: String = "",
    val urlCd: String = "",
    val isLocal: Boolean = false,
    val isNas: Boolean = false,
    val hasDownloadRecord: Boolean = false,
    val nasSourceKey: String = "",
    val nasPath: String = "",
    val provider: String = "",
) {
    // Downloads share the online video's like; unrelated files can have identical names.
    val likeKey: String get() = when {
        isNas -> id.ifBlank { "nas:$src" }
        isLocal && !hasDownloadRecord -> "local:$src"
        else -> "video:${urlCd.ifBlank { id.ifBlank { src } }}"
    }
}

@Serializable
data class LikeRecord(val video: VideoEntry, val likedAt: Long)

fun MediaItem.toVideoEntry() = VideoEntry(
    id = id, src = url, poster = thumbnail, title = title, pv = pv, favorite = favorite,
    commentCount = commentCount, durationSec = duration, postedAt = postedAt, tweetUrl = tweetUrl,
    tweetAccount = tweetAccount, authorUrl = authorUrl, urlCd = urlCd, provider = provider,
)

fun LocalMediaItem.toVideoEntry(thumb: String = "") = VideoEntry(
    id = id, src = uri, poster = coverPath ?: thumb, title = title, durationSec = durationSec,
    postedAt = postedAt, tweetUrl = tweetUrl, tweetAccount = tweetAccount, authorUrl = authorUrl,
    urlCd = urlCd, isLocal = true, hasDownloadRecord = hasDownloadRecord,
)

val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

enum class PlayMode(val label: String) {
    ONE("单个循环"), ORDERED("顺序播放"), LIST("列表循环"), RANDOM("随机播放");

    fun next(index: Int, size: Int, random: kotlin.random.Random = kotlin.random.Random.Default): Int? {
        if (index !in 0 until size) return null
        return when (this) {
            ONE -> index
            ORDERED -> (index + 1).takeIf { it < size }
            LIST -> (index + 1) % size
            RANDOM -> if (size == 1) index else (index + random.nextInt(1, size)) % size
        }
    }
}

enum class VideoFit(val label: String) {
    FIT("适应屏幕"), CROP("裁剪填满"), STRETCH("拉伸全屏"), WIDE("16:9"), CLASSIC("4:3")
}

enum class SeenFilter(val label: String) {
    ALL("全部显示"), FINISHED("隐藏已看完"), WATCHED("隐藏已看过")
}

enum class SeenPeriod(val label: String, val days: Int) {
    SESSION("本次使用", 0), DAY("24 小时", 1), WEEK("7 天", 7), MONTH("30 天", 30), ALWAYS("不限时间", -1)
}

enum class ResumePolicy(val label: String) {
    AUTO("自动续播"), LONG_ONLY("仅 5 分钟以上"), RESTART("从头播放")
}

val HOLD_SPEEDS = listOf(1.5f, 2f, 3f)

@Serializable
data class PlayerPrefs(
    val muted: Boolean = false,
    val mode: PlayMode = PlayMode.ONE,
    val portraitFit: VideoFit = VideoFit.FIT,
    val landscapeFit: VideoFit = VideoFit.FIT,
    val seekGesture: Boolean = true,
    val brightnessGesture: Boolean = true,
    val volumeGesture: Boolean = true,
    val zoomGesture: Boolean = true,
    val sensitivity: Float = 1f,
    val wifiOnly: Boolean = false,
    val playbackRate: Float = 1f,
    val resumePolicy: ResumePolicy = ResumePolicy.AUTO,
    val holdSpeed: Float = 2f,
)

@Serializable
data class DownloadRecord(
    val id: String,
    val title: String,
    val thumbnail: String = "",
    val url: String,
    val filePath: String = "",
    val downloadedAt: Long = 0,
)

@Serializable
data class ProxyScheme(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
)

@Serializable
data class ProxyConfig(
    val enabled: Boolean = false,
    val schemes: List<ProxyScheme> = emptyList(),
    val selectedId: String = "",
)
