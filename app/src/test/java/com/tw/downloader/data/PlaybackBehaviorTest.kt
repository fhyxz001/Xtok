package com.tw.downloader.data

import androidx.compose.ui.geometry.Offset
import com.tw.downloader.data.model.*
import com.tw.downloader.data.player.*
import com.tw.downloader.ui.screens.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PlaybackBehaviorTest {
    @Test fun prefersReadableDownloadsWithoutChangingIdentityOrMixingSources() = runTest {
        val video = VideoEntry("id", "https://example.invalid/clip", urlCd = "old")
        val auto = PlaybackRequest()
        assertEquals("content://video/1", auto.resolve(video) { id, alias ->
            assertEquals("id", id)
            assertEquals("old", alias)
            "content://video/1"
        })
        assertEquals(video.src, auto.resolve(video) { _, _ -> null })
        assertEquals("video:old", video.likeKey)
        val online = PlaybackRequest(true, 12_000)
        assertEquals(video.src, online.resolve(video) { _, _ -> error("manual switch must not query disk") })
        assertEquals(12_000L, online.positionMs)
        listOf(video.copy(isLocal = true), video.copy(isNas = true)).forEach { other ->
            assertEquals(other.src, auto.resolve(other) { _, _ -> error("unrelated source") })
        }
    }

    @Test fun handlesQueueBoundariesWithoutRandomImmediateRepeats() {
        assertEquals(1, PlayMode.ONE.next(1, 3))
        assertNull(PlayMode.ORDERED.next(2, 3))
        assertEquals(2, PlayMode.ORDERED.next(1, 3))
        assertEquals(0, PlayMode.LIST.next(2, 3))
        val random = Random(42)
        repeat(100) {
            val next = PlayMode.RANDOM.next(2, 5, random)!!
            assertTrue(next in 0..4 && next != 2)
        }
        PlayMode.entries.forEach { assertNull(it.next(0, 0)) }
        assertEquals(0, PlayMode.RANDOM.next(0, 1))
    }

    @Test fun gestureDirectionPreservesMiddlePagingAndGesturesAreAlwaysOn() {
        val prefs = PlayerPrefs()
        assertEquals(DragAction.PAGE, dragAction(.5f, 12f, -90f, prefs))
        assertEquals(DragAction.SEEK, dragAction(.1f, -90f, 10f, prefs))
        assertEquals(DragAction.BRIGHTNESS, dragAction(.1f, 12f, -90f, prefs))
        assertEquals(DragAction.VOLUME, dragAction(.9f, 12f, 90f, prefs))
        assertEquals(DragAction.BRIGHTNESS, dragAction(.1f, 12f, -90f, prefs.copy(brightnessGesture = false)))
        assertEquals(DragAction.VOLUME, dragAction(.9f, 12f, 90f, prefs.copy(volumeGesture = false)))
        assertEquals(DragAction.SEEK, dragAction(.1f, -90f, 10f, prefs.copy(seekGesture = false)))
        assertEquals(DragAction.SEEK, dragAction(.1f, -90f, 10f, prefs, homeFeed = true))
    }

    @Test fun seekAndPinchStayBounded() {
        assertEquals(0L, seekPosition(20_000, 60_000, -.5f, 1f))
        assertEquals(60_000L, seekPosition(20_000, 60_000, .5f, 2f))
        assertEquals(80_000L, seekPosition(20_000, 600_000, .5f, 1f))
        val transform = VideoTransform()
        transform.pinch(20f, Offset(400f, -400f), Offset(50f, 100f), 100, 200)
        assertEquals(4f, transform.zoom, 0f)
        assertEquals(Offset(150f, -300f), transform.offset)
        transform.pinch(.1f, Offset.Zero, Offset.Zero, 100, 200)
        assertEquals(1f, transform.zoom, 0f)
        assertEquals(Offset.Zero, transform.offset)
    }

    @Test fun prefetchRespectsMeteringBatteryLanAndDiskBudget() {
        fun plan(wifi: Boolean = true, metered: Boolean = false, restricted: Boolean = false,
                 low: Boolean = false, only: Boolean = false, nas: Boolean = false, free: Long = 1024 * MIB) =
            PrefetchPlan.choose(wifi, metered, 40_000, restricted, low, only, nas, free)
        assertEquals(4, plan().count)
        assertEquals(1, plan(wifi = false).count)
        assertEquals(1, plan(metered = true).count)
        assertEquals(1, plan(low = true).count)
        assertEquals(1, plan(nas = true).count)
        assertEquals(PrefetchPlan.OFF, plan(restricted = true))
        assertEquals(PrefetchPlan.OFF, plan(free = 32 * MIB))
        assertEquals(PrefetchPlan.OFF, plan(wifi = false, only = true))
        assertEquals(PrefetchPlan.OFF, plan(wifi = false, nas = true))
        assertEquals(2048 * MIB, PrefetchPlan.cacheLimit(100_000 * MIB))
        assertEquals(100 * MIB, PrefetchPlan.cacheLimit(1000 * MIB))
    }
}
