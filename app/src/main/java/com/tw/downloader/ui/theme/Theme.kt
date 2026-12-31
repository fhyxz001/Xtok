package com.tw.downloader.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Legacy enum names are part of the backup format.
enum class AppTheme(val label: String) {
    NIGHT("深色"), MINT("深色"), BLACK("深色"), GRAPHITE("深色"), ORANGE("深色"), LIGHT("浅色"), SYSTEM("跟随系统");

    internal val current: AppTheme
        get() = when (this) {
            LIGHT, SYSTEM -> this
            else -> NIGHT
        }

    companion object {
        internal val choices = listOf(NIGHT, LIGHT, SYSTEM)
    }
}

private val darkCard = Color(0xFF16161A)
private val darkRaised = Color(0xFF111114)
private val darkFill = Color(0xFF25252A)
private val darkMuted = Color(0xFFA8A8B3)
private val lightInk = Color(0xFF161823)
private val lightMuted = Color(0xFF5C5D65)
private val lightCard = Color(0xFFF8F8F8)
private val lightFill = Color(0xFFEEEEF0)
private val redInk = Color(0xFFC01038) // Brand red darkened for small text on white.

// Keep video, navigation and typography neutral; reserve red for actions and cyan for playback/download feedback.
private val douyinDark = darkColorScheme(
    primary = Heart,
    onPrimary = Color.Black,
    primaryContainer = darkFill,
    onPrimaryContainer = Color(0xFFFF617D), // Legible red for text on dark, raised surfaces.
    inversePrimary = redInk,
    secondary = darkMuted,
    onSecondary = Color.Black,
    secondaryContainer = darkFill,
    onSecondaryContainer = darkMuted,
    tertiary = Cyan,
    onTertiary = Color.Black,
    tertiaryContainer = darkFill,
    onTertiaryContainer = Color.White,
    background = Color.Black,
    onBackground = Color.White,
    surface = darkCard,
    onSurface = Color.White,
    surfaceVariant = darkFill,
    onSurfaceVariant = darkMuted,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = VideoBarBg,
    surfaceContainerLow = darkRaised,
    surfaceContainer = darkCard,
    surfaceContainerHigh = darkFill,
    surfaceContainerHighest = Color(0xFF303036),
    surfaceDim = darkRaised,
    surfaceBright = darkFill,
    inverseSurface = Color.White,
    inverseOnSurface = lightInk,
    outline = Color(0xFF62626C),
    outlineVariant = Color(0xFF29292E),
    error = Heart,
    onError = Color.Black,
    errorContainer = Color(0xFF3A141D),
    onErrorContainer = Color.White,
    scrim = Color.Black,
)

private val douyinLight = lightColorScheme(
    primary = Heart,
    onPrimary = Color.Black,
    primaryContainer = lightFill,
    onPrimaryContainer = redInk,
    inversePrimary = Heart,
    secondary = lightMuted,
    onSecondary = Color.White,
    secondaryContainer = lightFill,
    onSecondaryContainer = lightMuted,
    tertiary = lightInk,
    onTertiary = Color.White,
    tertiaryContainer = lightFill,
    onTertiaryContainer = lightInk,
    background = Color.White,
    onBackground = lightInk,
    surface = lightCard,
    onSurface = lightInk,
    surfaceVariant = lightFill,
    onSurfaceVariant = lightMuted,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = lightCard,
    surfaceContainer = lightCard,
    surfaceContainerHigh = lightFill,
    surfaceContainerHighest = Color(0xFFE5E5E9),
    surfaceDim = lightFill,
    surfaceBright = Color.White,
    inverseSurface = Color.Black,
    inverseOnSurface = Color.White,
    outline = Color(0xFF777780),
    outlineVariant = Color(0xFFDBDBDF),
    error = redInk,
    onError = Color.White,
    errorContainer = Color(0xFFFFE8ED),
    onErrorContainer = redInk,
    scrim = Color.Black,
)

private val DouyinShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp),
)

internal fun palette(theme: AppTheme, systemDark: Boolean) = when (theme.current) {
    AppTheme.LIGHT -> douyinLight
    AppTheme.SYSTEM -> if (systemDark) douyinDark else douyinLight
    else -> douyinDark
}

@Composable
fun TwTheme(theme: AppTheme = AppTheme.NIGHT, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = palette(theme, isSystemInDarkTheme()),
        typography = TwTypography,
        shapes = DouyinShapes,
        content = content,
    )
}
