package com.tw.downloader.data.player

import org.junit.Assert.*
import org.junit.Test

class SeekBarStateTest {
    private var time = 1_000L
    private fun bar(hintMs: Long = 0L) = SeekBarState(hintMs) { time }
    private fun playing(position: Long, duration: Long = 60_000, buffered: Long = 0, buffering: Boolean = false) =
        SeekSample(position, duration, buffered, seekable = true, ready = true, buffering = buffering)
    private val opening = SeekSample(0, 0)

    @Test fun followsPlaybackAndIgnoresReadingsFromAnotherItem() {
        val bar = bar(10_000)
        assertEquals(10_000L, bar.durationMs)
        assertNull(bar.sync(playing(15_000)))
        assertEquals(60_000L, bar.durationMs)
        assertEquals(.25f, bar.fraction, .0001f)
        assertNull(bar.sync(null))
        assertEquals(15_000L, bar.shownMs)
    }

    @Test fun readingsNeverMoveTheBarUnderTheFinger() {
        val bar = bar()
        bar.sync(playing(6_000))
        assertTrue(bar.begin(.5f))
        bar.sync(playing(9_000))
        assertEquals(30_000L, bar.shownMs)
        bar.dragTo(.75f)
        // The exact length often replaces the rounded one from the feed in the middle of a drag.
        bar.sync(playing(9_200, duration = 60_400))
        assertEquals(.75f, bar.fraction, 0f)
        assertEquals(45_300L, bar.release())
    }

    @Test fun dropStaysPutUntilPlaybackLandsThere() {
        val bar = bar()
        bar.sync(playing(2_000))
        bar.begin(.5f)
        assertEquals(30_000L, bar.release())
        assertFalse(bar.scrubbing)
        bar.sync(playing(2_240))
        assertEquals(30_000L, bar.shownMs)
        bar.sync(playing(30_000, buffering = true))
        assertEquals(30_000L, bar.shownMs)
        bar.sync(playing(30_100))
        bar.sync(playing(30_400))
        assertEquals(30_400L, bar.shownMs)
    }

    @Test fun aDropThatNeverLandsIsReleasedAfterAWhile() {
        val bar = bar()
        bar.sync(playing(2_000))
        bar.jumpTo(.5f)
        time += 2_900
        bar.sync(playing(4_000))
        assertEquals(30_000L, bar.shownMs)
        time += 200
        bar.sync(playing(4_200))
        assertEquals(4_200L, bar.shownMs)
    }

    @Test fun aClipThatIsStillOpeningCanBeDraggedAndSeeksOnceReady() {
        val bar = bar(20_000)
        assertTrue(bar.enabled)
        bar.sync(opening)
        assertTrue(bar.enabled)
        bar.begin(.5f)
        assertNull("nothing to seek in yet", bar.release())
        assertEquals(10_000L, bar.shownMs)
        time += 20_000
        assertNull(bar.sync(opening))
        assertEquals("waiting for the network is not a failed seek", 10_000L, bar.shownMs)
        assertEquals(10_000L, bar.sync(playing(0, duration = 20_300)))
        assertNull("only once", bar.sync(playing(10_000, duration = 20_300)))
        assertEquals(10_000L, bar.shownMs)
    }

    @Test fun onlyTheMediaItselfCanRefuseToSeek() {
        val bar = bar(20_000)
        assertFalse(bar.blocked)
        bar.jumpTo(.5f)
        val live = SeekSample(0, 20_000, seekable = false, ready = true)
        assertNull(bar.sync(live))
        assertTrue(bar.blocked)
        assertFalse(bar.enabled)
        assertEquals(0L, bar.shownMs)
        assertFalse(bar.begin(.5f))
        assertNull(bar.jumpTo(.5f))
    }

    @Test fun anUnknownLengthCannotBeDraggedUntilItIsKnown() {
        val bar = bar()
        assertFalse(bar.enabled)
        assertFalse(bar.blocked)
        assertFalse(bar.begin(.5f))
        assertEquals(0f, bar.fraction, 0f)
        bar.sync(playing(0))
        assertTrue(bar.begin(.5f))
    }

    @Test fun theEndIsReachableWithoutFinishingTheClip() {
        val long = bar()
        long.sync(playing(0))
        long.begin(0f)
        long.dragTo(4f)
        assertEquals(1f, long.fraction, 0f)
        assertEquals(59_600L, long.release())
        val short = bar()
        short.sync(playing(0, duration = 2_000))
        assertEquals(1_900L, short.jumpTo(1f))
        assertEquals(0L, short.jumpTo(-1f))
    }

    @Test fun cancellingReturnsOnlyWhenPreviewFramesMovedThePlayer() {
        val bar = bar()
        bar.sync(playing(12_000, buffered = 60_000))
        bar.begin(.5f)
        assertNull(bar.cancel())
        assertEquals(12_000L, bar.shownMs)
        bar.begin(.5f)
        assertEquals(30_000L, bar.nextPreview(idle = true, frames = ScrubFrames.CACHED))
        bar.sync(playing(30_000, buffered = 60_000))
        assertEquals(12_000L, bar.cancel())
        assertEquals(12_000L, bar.shownMs)
        assertNull(bar.release())
    }

    @Test fun previewsAskForOneFrameAtATimeAndStayInsideLoadedMedia() {
        val bar = bar()
        bar.sync(playing(0, buffered = 20_000))
        assertNull("not dragging", bar.nextPreview(true, ScrubFrames.ANY))
        bar.begin(.25f)
        assertNull(bar.nextPreview(true, ScrubFrames.NONE))
        assertNull("previous frame still loading", bar.nextPreview(false, ScrubFrames.CACHED))
        assertEquals(15_000L, bar.nextPreview(true, ScrubFrames.CACHED))
        assertNull("same place", bar.nextPreview(true, ScrubFrames.CACHED))
        bar.dragTo(.3f)
        assertNull("too soon", bar.nextPreview(true, ScrubFrames.CACHED))
        time += 100
        assertEquals(18_000L, bar.nextPreview(true, ScrubFrames.CACHED))
        // Seeking back shrinks the player's own buffer, not what has been loaded.
        bar.sync(playing(18_000, buffered = 18_000))
        time += 100
        bar.dragTo(.8f)
        assertNull("would cost data", bar.nextPreview(true, ScrubFrames.CACHED))
        assertEquals(48_000L, bar.nextPreview(true, ScrubFrames.ANY))
    }

    @Test fun previewAndAbortedDragNeverBecomeHistory() {
        val bar = bar()
        bar.sync(playing(12_000, buffered = 40_000))
        bar.begin(.5f)
        assertEquals(30_000L, bar.nextPreview(true, ScrubFrames.CACHED))
        bar.sync(playing(30_000))
        assertEquals(12_000L, bar.restingMs(30_000))
        bar.abort()
        assertEquals(12_000L, bar.restingMs(30_000))
        assertEquals(12_000L, bar.sync(playing(30_000)))
        assertEquals(12_500L, bar.restingMs(12_500))
    }

    @Test fun previewPolicyUsesResolvedAddressAndCache() {
        val phone = playbackOrigin("content://videos/1", nasEntry = true)
        val file = playbackOrigin("https://nas.invalid/video", nasEntry = true)
        val copy = playbackOrigin("https://nas.invalid/api/xtok/media/1")
        val relay = playbackOrigin("https://nas.invalid/api/xtok/relay/1")
        val online = playbackOrigin("https://example.invalid/video")
        assertEquals(ScrubFrames.ANY, scrubFrames(phone, cached = false, unmetered = false))
        assertEquals(ScrubFrames.CACHED, scrubFrames(file, cached = true, unmetered = false))
        assertEquals(ScrubFrames.NONE, scrubFrames(copy, cached = false, unmetered = false))
        assertEquals(ScrubFrames.ANY, scrubFrames(copy, cached = false, unmetered = true))
        assertEquals(ScrubFrames.NONE, scrubFrames(relay, cached = true, unmetered = true))
        assertEquals(ScrubFrames.NONE, scrubFrames(online, cached = false, unmetered = true))
        assertEquals(ScrubFrames.CACHED, scrubFrames(online, cached = true, unmetered = true))
        assertEquals(ScrubFrames.NONE, scrubFrames(phone, cached = true, unmetered = true, privateMode = true))
        assertEquals(ScrubFrames.NONE, scrubFrames(file, cached = true, unmetered = true, privateMode = true))
        assertEquals(ScrubFrames.NONE, scrubFrames(copy, cached = true, unmetered = true, privateMode = true))
        assertEquals(ScrubFrames.NONE, scrubFrames(online, cached = true, unmetered = true, privateMode = true))
    }

    @Test fun readsOftenEnoughForShortClipsWithoutBusyLoopsForLongOnes() {
        fun interval(duration: Long) = bar().apply { sync(playing(0, duration)) }.sampleIntervalMs
        assertEquals(33L, interval(8_000))
        assertEquals(100L, interval(90_000))
        assertEquals(250L, interval(3_600_000))
        assertEquals(120L, bar().sampleIntervalMs)
    }
}
