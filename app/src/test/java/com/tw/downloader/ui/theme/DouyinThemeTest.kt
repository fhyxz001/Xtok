package com.tw.downloader.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.VectorPath
import com.tw.downloader.ui.components.AppIcons
import com.tw.downloader.ui.navigation.Routes
import com.tw.downloader.ui.navigation.usesVideoCanvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinThemeTest {
    @Test fun legacyThemesUseDouyinDarkWithoutBreakingBackupNames() {
        val dark = palette(AppTheme.NIGHT, systemDark = false)
        for (name in listOf("MINT", "BLACK", "GRAPHITE", "ORANGE")) {
            val legacy = AppTheme.valueOf(name)
            assertEquals(AppTheme.NIGHT, legacy.current)
            assertSame(dark, palette(legacy, systemDark = false))
        }
    }

    @Test fun videoRoutesAlwaysUseDarkCanvasEvenWhenLibraryUsesLightTheme() {
        for (route in listOf(Routes.HOME, Routes.PLAYER, Routes.NAS_SHORT)) {
            assertTrue(route, usesVideoCanvas(route))
        }
        for (route in listOf(Routes.WATERFALL, Routes.NAS, Routes.LOCAL, Routes.DOWNLOADS, Routes.MANAGER, Routes.SETTINGS)) {
            assertTrue(route, !usesVideoCanvas(route))
        }
    }

    @Test fun feedAndGridUseTheSameSilhouettesForFilledAndOutlinedIcons() {
        for ((filled, outline) in listOf(AppIcons.Like to AppIcons.LikeOutline, AppIcons.Play to AppIcons.PlayOutline)) {
            val solid = filled.root[0] as VectorPath
            val line = outline.root[0] as VectorPath
            assertEquals(solid.pathData, line.pathData)
            assertTrue(solid.fill != null && solid.stroke == null)
            assertTrue(line.fill == null && line.stroke != null)
        }
        assertTrue(AppIcons.Back.autoMirror)
        assertTrue(!AppIcons.Play.autoMirror)
    }

    @Test fun actionLabelsStayReadableOnPagesCardsAndSheets() {
        for (theme in listOf(AppTheme.NIGHT, AppTheme.LIGHT)) {
            val scheme = palette(theme, systemDark = false)
            val ink = scheme.onPrimaryContainer.luminance()
            for (surface in listOf(scheme.background, scheme.surface, scheme.surfaceContainerLow,
                scheme.primaryContainer, scheme.surfaceContainerHighest)) {
                val bg = surface.luminance()
                val contrast = (maxOf(ink, bg) + .05f) / (minOf(ink, bg) + .05f)
                assertTrue("$theme action label on $surface: $contrast", contrast >= 4.5f)
            }
        }
    }

    @Test fun systemThemeSwitchesCanvasWithoutChangingBrandRed() {
        val dark = palette(AppTheme.SYSTEM, systemDark = true)
        val light = palette(AppTheme.SYSTEM, systemDark = false)
        assertEquals(Color.Black, dark.background)
        assertEquals(Color.White, light.background)
        assertEquals(Color(0xFF161616), dark.surfaceContainerLowest)
        assertEquals(Color.White, light.surfaceContainerLowest)
        assertEquals(Color(0xFF25F4EE), dark.tertiary)
        for (scheme in listOf(dark, light)) {
            assertEquals(Color(0xFFFE2C55), scheme.primary)
            assertTrue((scheme.primary.luminance() + .05f) / (scheme.onPrimary.luminance() + .05f) >= 4.5f)
        }
    }
}
