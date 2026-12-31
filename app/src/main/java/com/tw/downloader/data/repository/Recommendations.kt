package com.tw.downloader.data.repository

import android.content.Context
import androidx.compose.runtime.*
import com.tw.downloader.data.model.*
import com.tw.downloader.utils.FormatUtils
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.ln

private fun String.handleKey() = trim().trimStart('@').lowercase()

@Serializable
internal data class Interests(
    val authors: Map<String, Int> = emptyMap(),
    val finished: List<String> = emptyList(),
) {
    fun signal(video: VideoEntry, weight: Int, completed: Boolean = false): Interests {
        if (video.isNas || (video.isLocal && !video.hasDownloadRecord)) return this
        val key = video.tweetAccount.handleKey()
        val repeat = completed && video.likeKey in finished
        val score = ((authors[key] ?: 0) + weight + if (repeat) 4 else 0).coerceIn(-24, 24)
        val updated = if (key.isBlank()) authors else LinkedHashMap(authors).apply {
            remove(key)
            if (score != 0) put(key, score)
            if (size > 500) remove(keys.first())
        }
        return Interests(updated, if (completed) (listOf(video.likeKey) + (finished - video.likeKey)).take(500) else finished)
    }
}

/** Stable exploration within one session; avoid back-to-back authors while alternatives exist. */
internal fun recommend(candidates: List<MediaItem>, interests: Interests, seed: Int, now: Long): List<MediaItem> {
    val finished = interests.finished.toHashSet()
    val ranked = candidates.asSequence().filter { !it.ignored && it.authorRelation != AuthorRelation.BLOCK }
        .map { item ->
            val author = item.tweetAccount.handleKey()
            val popular = ln(1.0 + (item.pv ?: 0L).coerceAtLeast(0)) * .45
            val age = FormatUtils.parseTimestampMs(item.postedAt)?.let { (now - it).coerceAtLeast(0) / 86_400_000L }
            val fresh = if (age == null) 0.0 else 4.0 / (1.0 + age / 7.0)
            val explore = ("$seed:${item.id}".hashCode().toUInt() % 101u).toInt() / 32.0
            val score = popular + fresh + explore + (interests.authors[author] ?: 0) +
                (if (item.authorRelation == AuthorRelation.FOLLOW) 8 else 0) -
                (if (item.toVideoEntry().likeKey in finished) 32 else 0)
            Triple(item, author, score)
        }.sortedByDescending { it.third }.toList()
    val groups = ranked.groupBy { it.second }.values.map { ArrayDeque(it) }
    val queue = java.util.PriorityQueue(compareByDescending<ArrayDeque<Triple<MediaItem, String, Double>>> { it.first().third }
        .thenBy { it.first().first.id })
    queue.addAll(groups)
    return buildList {
        var last = ""
        while (queue.isNotEmpty()) {
            val top = queue.remove()
            val group = if (last.isNotEmpty() && top.first().second == last && queue.isNotEmpty()) {
                queue.remove().also { queue.add(top) }
            } else top
            val (item, author) = group.removeFirst()
            add(item)
            last = author
            if (group.isNotEmpty()) queue.add(group)
        }
    }
}

/** Opt in. No replay of old history after the user clears the model. */
internal class Recommendations(context: Context, private val incognito: () -> Boolean) {
    private val prefs = context.getSharedPreferences("personal", Context.MODE_PRIVATE)
    var enabled by mutableStateOf(prefs.getBoolean("learn", false))
        private set
    private var profile by mutableStateOf(runCatching {
        Json.decodeFromString<Interests>(prefs.getString("profile", "{}").orEmpty())
    }.getOrDefault(Interests()))
    val hasLearnedPreferences get() = profile.authors.isNotEmpty() || profile.finished.isNotEmpty()
    private val seed = kotlin.random.Random.nextInt()
    fun rank(items: List<MediaItem>) = recommend(items, if (enabled && !incognito()) profile else Interests(), seed, System.currentTimeMillis())
    fun enable(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("learn", value).apply()
    }
    fun clear() {
        profile = Interests()
        prefs.edit().remove("profile").apply()
    }
    fun signal(video: VideoEntry, weight: Int, completed: Boolean = false) {
        if (!enabled || incognito()) return
        val next = profile.signal(video, weight, completed)
        if (next == profile) return
        profile = next
        prefs.edit().putString("profile", Json.encodeToString(next)).apply()
    }
}
