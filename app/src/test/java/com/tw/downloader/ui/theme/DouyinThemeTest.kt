package com.tw.downloader.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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

    @Test fun systemThemeSwitchesCanvasWithoutChangingBrandRed() {
        val dark = palette(AppTheme.SYSTEM, systemDark = true)
        val light = palette(AppTheme.SYSTEM, systemDark = false)
        assertEquals(Color.Black, dark.background)
        assertEquals(Color.White, light.background)
        assertEquals(Color(0xFF25F4EE), dark.tertiary)
        for (scheme in listOf(dark, light)) {
            assertEquals(Color(0xFFFE2C55), scheme.primary)
            assertTrue((scheme.primary.luminance() + .05f) / (scheme.onPrimary.luminance() + .05f) >= 4.5f)
        }
    }
}
