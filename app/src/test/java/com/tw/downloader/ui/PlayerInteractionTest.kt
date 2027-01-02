package com.tw.downloader.ui

import com.tw.downloader.data.model.PlayerPrefs
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.ui.components.heartFrame
import com.tw.downloader.ui.components.tabStep
import com.tw.downloader.ui.screens.DragAction
import com.tw.downloader.ui.screens.PageAnchor
import com.tw.downloader.ui.screens.TapStreak
import com.tw.downloader.ui.screens.dragAction
import org.junit.Assert.*
import org.junit.Test

class PlayerInteractionTest {
    @Test fun aStreakOfTapsLikesOncePerTapAndNeverPauses() {
        var time = 0L
        val streak = TapStreak({ time })
        // First pair: an ordinary double tap.
        assertFalse(streak.press())
        time += 150
        assertFalse(streak.press())
        assertTrue(streak.doubleTap())
        // Third and fourth tap each get a heart as they land, the pair they form adds none.
        time += 150
        assertTrue(streak.press())
        time += 150
        assertTrue(streak.press())
        assertFalse(streak.doubleTap())
        // A fifth tap without a partner is still part of the streak.
        time += 150
        assertTrue(streak.press())
        assertFalse(streak.tap())
        // Later the same touch plays or pauses again.
        time += 2_000
        assertFalse(streak.press())
        assertTrue(streak.tap())
    }

    @Test fun aSidewaysDragChangesTabOnDistanceOrFlickAndCanBeTakenBack() {
        assertEquals(0, tabStep(.2f, 0f))
        assertEquals(1, tabStep(.4f, 0f))
        assertEquals(-1, tabStep(-.4f, 0f))
        assertEquals(1, tabStep(.1f, 3f))
        assertEquals(-1, tabStep(-.1f, -3f))
        assertEquals("flicked back", 0, tabStep(.5f, -3f))
        assertEquals("barely touched", 0, tabStep(.01f, 3f))
    }

    @Test fun inPortraitEveryVerticalSwipeTurnsThePageEvenAtTheEdges() {
        val prefs = PlayerPrefs()
        for (x in listOf(.02f, .5f, .98f)) {
            assertEquals(DragAction.PAGE, dragAction(x, 5f, -90f, prefs, homeFeed = true))
            assertEquals(DragAction.SEEK, dragAction(x, 90f, 5f, prefs, homeFeed = true))
        }
        assertEquals(DragAction.BRIGHTNESS, dragAction(.02f, 5f, -90f, prefs))
    }

    @Test fun theHeartPopsRestsAndLeaves() {
        assertTrue(heartFrame(.14f).scale > 1.1f)
        assertEquals(1f, heartFrame(.45f).scale, .001f)
        assertEquals(1f, heartFrame(.45f).alpha, .001f)
        assertEquals(0f, heartFrame(.45f).lift, .001f)
        assertEquals(0f, heartFrame(1f).alpha, .001f)
        assertEquals(1f, heartFrame(1f).lift, .001f)
    }

    @Test fun removingEarlierVideosKeepsThePlayingOne() {
        val videos = listOf("a", "b", "c", "d").map { VideoEntry(it, "https://example.invalid/$it") }
        val anchor = PageAnchor()
        assertEquals(2, anchor.locate(videos, 2))
        anchor.keep(videos, 2, 2)
        val shorter = videos.drop(1)
        // The pager still reports the old number until it has been measured again.
        assertEquals(1, anchor.locate(shorter, 2))
        anchor.keep(shorter, 2, 1)
        assertEquals(1, anchor.locate(shorter, 2))
        assertEquals(1, anchor.locate(shorter, 1))
        anchor.keep(shorter, 1, 1)
        // A swipe changes the number, and that always wins.
        assertEquals(2, anchor.locate(shorter, 2))
        // The playing video itself is gone: stay on the same place in the list.
        assertEquals(1, anchor.locate(shorter.filterNot { it.id == "c" }, 1))
    }
}