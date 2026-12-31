package com.tw.downloader.data.player

import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

internal enum class PlaybackPhase { RESOLVING, FIRST_FRAME, PLAYING, REBUFFERING, FAILED }
internal enum class StartupSource { LOCAL, ONLINE_COLD, ONLINE_WARM, NAS }

/** One load per prepare attempt, not per URL; retries of the same URL get a new media ID. */
internal class PlaybackLoad(val committedAt: Long = SystemClock.elapsedRealtime()) {
    val mediaId = "playback-${nextId.incrementAndGet()}"
    var resolvedAt = committedAt
    var preparedAt by mutableStateOf<Long?>(null)
    var source: StartupSource? = null
    var firstFrame by mutableStateOf(false)
        private set
    var buffering by mutableStateOf(false)
    var error by mutableStateOf("")
    private val firstCacheReadAt = AtomicLong(Long.MAX_VALUE)

    val phase: PlaybackPhase get() = when {
        error.isNotEmpty() -> PlaybackPhase.FAILED
        firstFrame && buffering -> PlaybackPhase.REBUFFERING
        firstFrame -> PlaybackPhase.PLAYING
        preparedAt == null -> PlaybackPhase.RESOLVING
        else -> PlaybackPhase.FIRST_FRAME
    }

    fun readCache() { firstCacheReadAt.compareAndSet(Long.MAX_VALUE, SystemClock.elapsedRealtime()) }

    fun rendered(at: Long): Boolean {
        val prepared = preparedAt ?: return false
        if (firstFrame || error.isNotEmpty() || at < prepared) return false
        firstFrame = true
        source?.let {
            val bucket = if (it == StartupSource.ONLINE_COLD && firstCacheReadAt.get() <= at) StartupSource.ONLINE_WARM else it
            StartupMetrics.record(bucket, resolvedAt - committedAt, prepared - resolvedAt, at - prepared)
        }
        return true
    }

    @OptIn(UnstableApi::class)
    fun matches(event: AnalyticsListener.EventTime): Boolean {
        val timeline = event.timeline
        return event.windowIndex in 0 until timeline.windowCount &&
            timeline.getWindow(event.windowIndex, Timeline.Window()).mediaItem.mediaId == mediaId
    }

    companion object { private val nextId = AtomicLong() }
}

/** Bounded, process-local diagnostics. Never log a title, URI, account or path. */
private object StartupMetrics {
    private const val TAG = "PlaybackStartup"
    private const val WINDOW = 128
    private val samples = mutableMapOf<StartupSource, ArrayDeque<List<Long>>>()

    @Synchronized
    fun record(source: StartupSource, resolve: Long, prepare: Long, render: Long) {
        val sample = listOf(resolve, prepare, render, resolve + prepare + render)
        val bucket = samples.getOrPut(source) { ArrayDeque() }
        if (bucket.size == WINDOW) bucket.removeFirst()
        bucket.addLast(sample)
        val phases = listOf("commitToSource", "sourceToPrepare", "prepareToFrame", "total")
        val summary = phases.mapIndexed { i, name ->
            val times = bucket.map { it[i] }.sorted()
            fun percentile(p: Double) = times[ceil(times.size * p).toInt() - 1]
            "$name=${sample[i]}/${percentile(.50)}/${percentile(.95)}ms"
        }.joinToString(" ")
        Log.d(TAG, "$source n=${bucket.size} (latest/P50/P95) $summary")
    }
}
