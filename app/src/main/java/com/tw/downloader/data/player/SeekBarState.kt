package com.tw.downloader.data.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs

/** One reading of the player, already limited to the item the bar belongs to. */
internal data class SeekSample(
    val positionMs: Long,
    val durationMs: Long,
    val bufferedMs: Long = 0L,
    val seekable: Boolean = false,
    /** The container has been parsed, so [seekable] is an answer and not just the default. */
    val ready: Boolean = false,
    val buffering: Boolean = false,
)

/** Which preview frames a drag may request. [CACHED] stays inside what this load has already fetched and stored. */
internal enum class ScrubFrames { NONE, CACHED, ANY }

internal enum class BarTouch { UNDECIDED, DRAG, LEAVE }

/** What a finger that went down on the bar is doing. A swipe along the other axis is neither a drag nor a tap. */
internal fun barTouch(dx: Float, dy: Float, slop: Float): BarTouch = when {
    abs(dx) <= slop && abs(dy) <= slop -> BarTouch.UNDECIDED
    abs(dx) >= abs(dy) -> BarTouch.DRAG
    else -> BarTouch.LEAVE
}

/**
 * All the rules of a progress bar, free of player, gesture and view code.
 * Readings never move a bar under the finger, and a drop stays put until playback lands on it.
 */
@Stable
internal class SeekBarState(durationHintMs: Long = 0L, private val now: () -> Long) {
    var durationMs by mutableLongStateOf(durationHintMs.coerceAtLeast(0L))
        private set
    private var positionMs by mutableLongStateOf(0L)
    /** How far the playhead can run without waiting, for display. */
    private var bufferedMs by mutableLongStateOf(0L)
    // One stretch without gaps that this load has fetched. Resuming at minute 50 does not load the first 50.
    private var loadedFrom = NEVER
    private var loadedTo = NEVER
    private var ready by mutableStateOf(false)
    private var seekable by mutableStateOf(false)

    var scrubbing by mutableStateOf(false)
        private set
    private var finger by mutableFloatStateOf(0f)
    private var target by mutableStateOf<Long?>(null)
    private var targetAt = 0L
    private var waiting = false
    private var originMs = 0L
    private var previewMs = NEVER
    private var previewAt = NEVER

    /** Only the media itself can refuse. A clip that is still opening accepts a drop and applies it later. */
    val blocked: Boolean get() = ready && !seekable
    val enabled: Boolean get() = durationMs > 0L && !blocked

    val shownMs: Long
        get() {
            if (durationMs <= 0L) return positionMs
            val at = if (scrubbing) (finger.toDouble() * durationMs).toLong() else target ?: positionMs
            return at.coerceIn(0L, durationMs)
        }
    val fraction: Float
        get() = when {
            scrubbing -> finger
            durationMs <= 0L -> 0f
            else -> (shownMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)
        }
    val bufferedFraction: Float
        get() = if (durationMs <= 0L) 0f else (bufferedMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)

    /** A reading per visible step: short clips move every frame, an hour-long one hardly at all. */
    val sampleIntervalMs: Long
        get() = if (durationMs <= 0L) 120L else (durationMs / 900L).coerceIn(33L, 250L)

    // Dropping on the very last frame ends the clip at once, which restarts a loop or turns the page.
    private val lastStopMs: Long get() = (durationMs - minOf(400L, durationMs / 20L)).coerceAtLeast(0L)

    /** A retry or another source starts over: nothing of it is loaded, and a drop has to wait until it is ready. */
    fun reopen() {
        ready = false
        bufferedMs = 0L
        loadedFrom = NEVER
        loadedTo = NEVER
    }

    private fun noteLoaded(from: Long, to: Long) {
        if (to <= from) return
        val joins = loadedFrom != NEVER && from <= loadedTo && to >= loadedFrom
        loadedFrom = if (joins) minOf(loadedFrom, from) else from
        loadedTo = if (joins) maxOf(loadedTo, to) else to
    }

    /**
     * Takes one reading, or null while the player still holds another item.
     * Returns a position to seek to when an earlier drop, or the way back from an aborted drag, can be applied.
     */
    fun sync(sample: SeekSample?): Long? {
        if (sample == null) {
            reopen()
            return null
        }
        if (sample.durationMs > 0L) durationMs = sample.durationMs
        positionMs = sample.positionMs.coerceAtLeast(0L)
        // Right after a jump back the player still reports the old far end, as if everything up to it were loaded.
        if (!sample.buffering) noteLoaded(positionMs, sample.bufferedMs)
        bufferedMs = if (positionMs in loadedFrom..loadedTo) loadedTo else positionMs
        ready = sample.ready
        seekable = sample.seekable
        if (blocked) scrubbing = false
        val chosen = target ?: return null
        if (waiting) {
            if (!ready) return null
            waiting = false
            if (!seekable) {
                target = null
                return null
            }
            return aim(chosen)
        }
        val landed = positionMs - chosen in -LANDED_BEFORE_MS..LANDED_AFTER_MS
        // Never hold forever: a server may move the drop to another keyframe.
        if ((landed && !sample.buffering) || now() - targetAt >= HOLD_MS) target = null
        return null
    }

    /** Starts a drag at [at], or from the current position. False when there is nothing to drag yet. */
    fun begin(at: Float = fraction): Boolean {
        if (!enabled) return false
        originMs = shownMs
        previewMs = NEVER
        previewAt = NEVER
        finger = at.coerceIn(0f, 1f)
        scrubbing = true
        return true
    }

    fun dragTo(at: Float) {
        if (scrubbing) finger = at.coerceIn(0f, 1f)
    }

    /** Ends the drag. Null when the drop has to wait for the media, see [sync]. */
    fun release(): Long? {
        if (!scrubbing) return null
        val chosen = shownMs
        scrubbing = false
        return aim(chosen)
    }

    /** Ends the drag without moving. Returns where to go back to if preview frames moved the player. */
    fun cancel(): Long? {
        if (!scrubbing) return null
        scrubbing = false
        return if (previewMs == NEVER) null else aim(originMs)
    }

    /**
     * The gesture itself was taken away: the screen turned, or the page is closing. There is no safe player to
     * call at this point, so the way back is left for the next [sync], which only ever answers the same media.
     */
    fun abort() {
        if (!scrubbing) return
        scrubbing = false
        if (previewMs == NEVER) return
        target = originMs.coerceIn(0L, lastStopMs)
        targetAt = now()
        waiting = true
    }

    /** Where playback really is. Preview frames move the player, and must not end up in the history. */
    fun restingMs(playerMs: Long): Long = when {
        scrubbing && previewMs != NEVER -> originMs
        waiting -> target ?: playerMs
        else -> playerMs
    }

    /** A tap on the bar, or a step from an accessibility service. */
    fun jumpTo(at: Float): Long? = if (begin(at)) release() else null

    private fun aim(chosen: Long): Long? {
        val stop = chosen.coerceIn(0L, lastStopMs)
        target = stop
        targetAt = now()
        waiting = !ready
        return if (waiting) null else stop
    }

    /**
     * The frame to show under the finger. [idle] means the previous one has arrived, so a slow
     * source gets at most one request at a time.
     */
    fun nextPreview(idle: Boolean, frames: ScrubFrames): Long? {
        if (!scrubbing || !ready || !seekable || !idle || frames == ScrubFrames.NONE) return null
        val wanted = shownMs.coerceAtMost(lastStopMs)
        if (frames == ScrubFrames.CACHED && wanted !in loadedFrom..loadedTo) return null
        val last = if (previewMs == NEVER) originMs else previewMs
        if (abs(wanted - last) < PREVIEW_STEP_MS) return null
        if (previewAt != NEVER && now() - previewAt < PREVIEW_GAP_MS) return null
        previewMs = wanted
        previewAt = now()
        return wanted
    }

    private companion object {
        const val NEVER = -1L
        const val LANDED_BEFORE_MS = 400L
        const val LANDED_AFTER_MS = 1_500L
        const val HOLD_MS = 3_000L
        const val PREVIEW_STEP_MS = 120L
        const val PREVIEW_GAP_MS = 90L
    }
}
