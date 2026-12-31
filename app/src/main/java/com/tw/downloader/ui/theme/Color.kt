package com.tw.downloader.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

private val colors @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme
val Background @Composable @ReadOnlyComposable get() = colors.background
val BackgroundElevated @Composable @ReadOnlyComposable get() = colors.surfaceContainerLow
val Surface @Composable @ReadOnlyComposable get() = colors.surface
val SurfaceVariant @Composable @ReadOnlyComposable get() = colors.surfaceVariant
val Border @Composable @ReadOnlyComposable get() = colors.outlineVariant
val BorderStrong @Composable @ReadOnlyComposable get() = colors.outline
val Fill @Composable @ReadOnlyComposable get() = colors.onSurface.copy(.09f)
val FillSubtle @Composable @ReadOnlyComposable get() = colors.onSurface.copy(.05f)
val Accent @Composable @ReadOnlyComposable get() = colors.primary
val ActionInk @Composable @ReadOnlyComposable get() = colors.onPrimaryContainer
val OnAccent @Composable @ReadOnlyComposable get() = colors.onPrimary
val Heart = Color(0xFFFE2C55)
val Cyan = Color(0xFF25F4EE)
internal val BookmarkGold = Color(0xFFFFC83D)
internal val VideoBarBg = Color(0xFF161616)
val Success @Composable @ReadOnlyComposable get() = colors.tertiary
val Error @Composable @ReadOnlyComposable get() = colors.error
val TextPrimary @Composable @ReadOnlyComposable get() = colors.onSurface
val TextSecondary @Composable @ReadOnlyComposable get() = colors.onSurfaceVariant
val TextTertiary @Composable @ReadOnlyComposable get() = colors.onSecondaryContainer
val PureWhite = Color.White
val PlayerBg = Color.Black
val BottomBarBg @Composable @ReadOnlyComposable get() = colors.surfaceContainerLowest
