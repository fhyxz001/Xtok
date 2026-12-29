package com.tw.downloader.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color

enum class AppTheme(val label: String) {
    NIGHT("霓虹黑"), MINT("深海薄荷"), BLACK("OLED 纯黑"), GRAPHITE("石墨灰"), ORANGE("暖橙"), LIGHT("浅色"), SYSTEM("跟随系统")
}

private val mint = darkColorScheme(
    primary = Color(0xFF6CE7CB), onPrimary = Color(0xFF082920),
    secondary = Color(0xFFB2BBCB), onSecondary = Color(0xFF0D1015),
    tertiaryContainer = Color(0xFFFFCD82), background = Color(0xFF0D1015),
    onBackground = Color(0xFFF4F6FA), surface = Color(0xFF1B2029), onSurface = Color(0xFFF4F6FA),
    surfaceVariant = Color(0xFF272E39), onSurfaceVariant = Color(0xFFB2BBCB), onSecondaryContainer = Color(0xFF929DAF),
    surfaceContainerLow = Color(0xFF14181F), surfaceContainerLowest = Color(0xFF12161D),
    outline = Color(0x33FFFFFF), outlineVariant = Color(0x16FFFFFF), error = Color(0xFFFF8A92), onError = Color.Black,
)

private val night = darkColorScheme(
    primary = Heart, onPrimary = Color.White, secondary = Cyan, onSecondary = Color.Black,
    background = Color(0xFF101012), onBackground = Color.White,
    surface = Color(0xFF1C1C20), onSurface = Color(0xFFF9F9FA),
    surfaceVariant = Color(0xFF2A2A2F), onSurfaceVariant = Color(0xFFC0C0C7),
    surfaceContainerLowest = Color(0xFF080809), surfaceContainerLow = Color(0xFF17171B),
    onSecondaryContainer = Color(0xFF9999A2), tertiaryContainer = Gold,
    outlineVariant = Color(0x1AFFFFFF), outline = Color(0x40FFFFFF), error = Color(0xFFFF6B80),
)

private fun palette(theme: AppTheme, dark: Boolean): ColorScheme {
    val base = when (theme) {
        AppTheme.NIGHT -> night
        AppTheme.BLACK -> mint.copy(background = Color.Black, surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF090909), surface = Color(0xFF111111), surfaceVariant = Color(0xFF222222))
        AppTheme.GRAPHITE -> mint.copy(primary = Color(0xFFBED2EC), background = Color(0xFF202124),
            surfaceContainerLowest = Color(0xFF26272A), surfaceContainerLow = Color(0xFF292A2D),
            surface = Color(0xFF313236), surfaceVariant = Color(0xFF404247), onSurface = Color(0xFFE0E1E5))
        AppTheme.ORANGE -> mint.copy(primary = Color(0xFFFFAD67), onPrimary = Color(0xFF381900),
            background = Color(0xFF181310), surfaceContainerLowest = Color(0xFF1F1914),
            surfaceContainerLow = Color(0xFF261E19), surface = Color(0xFF302620), surfaceVariant = Color(0xFF47392E))
        AppTheme.LIGHT, AppTheme.SYSTEM -> if (theme == AppTheme.SYSTEM && dark) night else lightColorScheme(
            primary = Color(0xFFD71546), onPrimary = Color.White, background = Color(0xFFF6F6F7),
            surface = Color.White, surfaceContainerLow = Color(0xFFF8FAFC), surfaceContainerLowest = Color.White,
            surfaceVariant = Color(0xFFEEEEF0), onSecondaryContainer = Color(0xFF586775),
            tertiaryContainer = Color(0xFF955100), outline = Color(0x40000000), outlineVariant = Color(0x18000000))
        AppTheme.MINT -> mint
    }
    return base.copy(primaryContainer = base.surfaceVariant, onPrimaryContainer = base.primary,
        surfaceContainerHigh = base.surfaceVariant, surfaceContainer = base.surface, tertiary = if (base === night) Cyan else base.primary)
}

@Composable
fun TwTheme(theme: AppTheme = AppTheme.NIGHT, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = remember(theme, dark) { palette(theme, dark) }, typography = TwTypography, content = content)
}
