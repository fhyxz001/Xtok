package com.tw.downloader.viewmodel

/** Real time spent playing, independent of seeks, playback speed, resume offsets and buffering. */
internal class WatchClock(private val now: () -> Long) {
    private var started: Long? = null
    private var accumulated = 0L
    val elapsedMs: Long get() = accumulated + (started?.let { now() - it } ?: 0L)

    fun playing(active: Boolean) {
        if (active && started == null) started = now()
        if (!active && started != null) {
            accumulated = elapsedMs
            started = null
        }
    }
}
