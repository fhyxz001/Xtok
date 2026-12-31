package com.tw.downloader.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.tw.downloader.R

/** Round-ended strokes for navigation; solid silhouettes for actions over video. */
internal object AppIcons {
    private val ink = SolidColor(Color.Black)

    private fun glyph(name: String, solid: Boolean = false, mirror: Boolean = false, draw: PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirror).apply {
            path(fill = if (solid) ink else null, stroke = if (solid) null else ink,
                strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw)
        }.build()

    val Home = glyph("Home") {
        moveTo(3f, 10.5f); lineTo(12f, 3f); lineTo(21f, 10.5f); verticalLineTo(20.5f); horizontalLineTo(3f); close()
        moveTo(9.5f, 20.5f); verticalLineTo(14f); horizontalLineTo(14.5f); verticalLineTo(20.5f)
    }
    val Discover = glyph("Discover") {
        moveTo(21f, 12f); arcToRelative(9f, 9f, 0f, true, true, -18f, 0f); arcToRelative(9f, 9f, 0f, true, true, 18f, 0f)
        moveTo(15.5f, 8.5f); lineTo(13.5f, 13.5f); lineTo(8.5f, 15.5f); lineTo(10.5f, 10.5f); close()
    }
    val Local = glyph("Local") {
        moveTo(3f, 6f); horizontalLineTo(9f); lineTo(11f, 8f); horizontalLineTo(21f)
        verticalLineTo(20f); horizontalLineTo(3f); close()
        moveTo(10f, 12f); lineTo(14f, 14.5f); lineTo(10f, 17f); close()
    }
    val Menu = glyph("Menu") {
        moveTo(3f, 5f); horizontalLineTo(21f)
        moveTo(3f, 12f); horizontalLineTo(21f)
        moveTo(3f, 19f); horizontalLineTo(16f)
    }
    val Search = glyph("Search") {
        moveTo(18.5f, 10.5f)
        arcToRelative(8f, 8f, 0f, true, true, -16f, 0f)
        arcToRelative(8f, 8f, 0f, true, true, 16f, 0f)
        moveTo(16.2f, 16.2f); lineTo(22f, 22f)
    }
    val Back = glyph("Back", mirror = true) {
        moveTo(15.5f, 3.5f); lineTo(7f, 12f); lineTo(15.5f, 20.5f)
    }
    val Add = glyph("Add") {
        moveTo(4f, 12f); horizontalLineTo(20f)
        moveTo(12f, 4f); verticalLineTo(20f)
    }
    val Close = glyph("Close") {
        moveTo(5f, 5f); lineTo(19f, 19f)
        moveTo(5f, 19f); lineTo(19f, 5f)
    }
    val Refresh = glyph("Refresh") {
        moveTo(20.5f, 10f); arcToRelative(8.7f, 8.7f, 0f, true, false, -.4f, 5.5f)
        moveTo(20.5f, 4.5f); verticalLineTo(10f); horizontalLineTo(15f)
    }
    val Sort = glyph("Sort") {
        moveTo(3f, 6f); horizontalLineTo(21f)
        moveTo(3f, 12f); horizontalLineTo(16f)
        moveTo(3f, 18f); horizontalLineTo(11f)
    }
    val Profile = glyph("Profile") {
        moveTo(16.5f, 7f)
        arcToRelative(4.5f, 4.5f, 0f, true, true, -9f, 0f)
        arcToRelative(4.5f, 4.5f, 0f, true, true, 9f, 0f)
        moveTo(3.5f, 21f); curveTo(4.5f, 12f, 19.5f, 12f, 20.5f, 21f)
    }
    val History = glyph("History") {
        moveTo(21.5f, 12f)
        arcToRelative(9.5f, 9.5f, 0f, true, true, -19f, 0f)
        arcToRelative(9.5f, 9.5f, 0f, true, true, 19f, 0f)
        moveTo(12f, 6.5f); verticalLineTo(12f); lineTo(16f, 14.5f)
    }
    val More = glyph("More", solid = true) {
        for (x in listOf(4f, 12f, 20f)) {
            moveTo(x - 2f, 12f)
            arcToRelative(2f, 2f, 0f, true, true, 4f, 0f)
            arcToRelative(2f, 2f, 0f, true, true, -4f, 0f)
            close()
        }
    }
    val Settings = glyph("Settings") {
        moveTo(10f, 2f); horizontalLineTo(14f); lineTo(14.7f, 4.5f)
        lineTo(17.1f, 5.9f); lineTo(19.6f, 5.3f); lineTo(21.6f, 8.7f)
        lineTo(19.8f, 10.6f); verticalLineTo(13.4f); lineTo(21.6f, 15.3f)
        lineTo(19.6f, 18.7f); lineTo(17.1f, 18.1f); lineTo(14.7f, 19.5f)
        lineTo(14f, 22f); horizontalLineTo(10f); lineTo(9.3f, 19.5f)
        lineTo(6.9f, 18.1f); lineTo(4.4f, 18.7f); lineTo(2.4f, 15.3f)
        lineTo(4.2f, 13.4f); verticalLineTo(10.6f); lineTo(2.4f, 8.7f)
        lineTo(4.4f, 5.3f); lineTo(6.9f, 5.9f); lineTo(9.3f, 4.5f); close()
        moveTo(15.5f, 12f)
        arcToRelative(3.5f, 3.5f, 0f, true, true, -7f, 0f)
        arcToRelative(3.5f, 3.5f, 0f, true, true, 7f, 0f)
    }
    val Filter = glyph("Filter") {
        moveTo(3f, 7f); horizontalLineTo(12f); moveTo(18f, 7f); horizontalLineTo(21f)
        moveTo(3f, 17f); horizontalLineTo(6f); moveTo(12f, 17f); horizontalLineTo(21f)
        for ((x, y) in listOf(12f to 7f, 6f to 17f)) {
            moveTo(x, y)
            arcToRelative(3f, 3f, 0f, true, true, 6f, 0f)
            arcToRelative(3f, 3f, 0f, true, true, -6f, 0f)
        }
    }
    val Select = glyph("Select") {
        moveTo(8f, 8f); lineTo(12f, 12f); lineTo(21f, 3f)
        moveTo(12f, 3f); horizontalLineTo(6f); quadTo(3f, 3f, 3f, 6f)
        verticalLineTo(18f); quadTo(3f, 21f, 6f, 21f); horizontalLineTo(18f)
        quadTo(21f, 21f, 21f, 18f); verticalLineTo(10f)
    }
    val Playlist = glyph("Playlist") {
        moveTo(3f, 5f); horizontalLineTo(21f)
        moveTo(3f, 12f); horizontalLineTo(11f)
        moveTo(3f, 19f); horizontalLineTo(11f)
        moveTo(16f, 11f); lineTo(22f, 15f); lineTo(16f, 19f); close()
    }

    private fun PathBuilder.heart() {
        moveTo(12f, 5.3f)
        curveTo(8.6f, 1.3f, 1.6f, 2.9f, 1.6f, 9.1f)
        curveTo(1.6f, 14.2f, 7.4f, 18.9f, 11f, 21.3f)
        quadTo(12f, 22f, 13f, 21.3f)
        curveTo(16.6f, 18.9f, 22.4f, 14.2f, 22.4f, 9.1f)
        curveTo(22.4f, 2.9f, 15.4f, 1.3f, 12f, 5.3f)
        close()
    }
    val Like = glyph("Like", solid = true) { heart() }
    val LikeOutline = glyph("LikeOutline") { heart() }
    val Bookmark = glyph("Bookmark", solid = true) {
        moveTo(10.7f, 2.4f); quadTo(12f, 0f, 13.3f, 2.4f)
        lineTo(16f, 7.9f); lineTo(22f, 8.8f); quadTo(24.4f, 9.3f, 22.6f, 11.2f)
        lineTo(18.3f, 15.4f); lineTo(19.3f, 21.2f); quadTo(19.6f, 23.8f, 17.3f, 22.5f)
        lineTo(12f, 19.7f); lineTo(6.7f, 22.5f); quadTo(4.4f, 23.8f, 4.7f, 21.2f)
        lineTo(5.7f, 15.4f); lineTo(1.4f, 11.2f); quadTo(-.4f, 9.3f, 2f, 8.8f)
        lineTo(8f, 7.9f); close()
    }
    private fun PathBuilder.triangle() {
        moveTo(5f, 4.6f); quadTo(5f, 1.7f, 7.6f, 3.2f)
        lineTo(20f, 10.4f); quadTo(22.7f, 12f, 20f, 13.6f)
        lineTo(7.6f, 20.8f); quadTo(5f, 22.3f, 5f, 19.4f); close()
    }
    val Pause = glyph("Pause", solid = true) {
        for (x in listOf(5f, 14f)) {
            moveTo(x, 5f); quadTo(x, 4f, x + 1f, 4f); horizontalLineTo(x + 4f)
            quadTo(x + 5f, 4f, x + 5f, 5f); verticalLineTo(19f)
            quadTo(x + 5f, 20f, x + 4f, 20f); horizontalLineTo(x + 1f)
            quadTo(x, 20f, x, 19f); close()
        }
    }
    private fun PathBuilder.speaker() {
        moveTo(3f, 9f); horizontalLineTo(7f); lineTo(12f, 4.5f)
        verticalLineTo(19.5f); lineTo(7f, 15f); horizontalLineTo(3f); close()
    }
    val Sound = glyph("Sound", mirror = true) {
        speaker()
        moveTo(16f, 9f); quadTo(18.7f, 12f, 16f, 15f)
        moveTo(19f, 6f); quadTo(24.7f, 12f, 19f, 18f)
    }
    val Muted = glyph("Muted", mirror = true) {
        speaker()
        moveTo(16f, 9.5f); lineTo(21f, 14.5f)
        moveTo(16f, 14.5f); lineTo(21f, 9.5f)
    }
    val Fullscreen = glyph("Fullscreen") {
        moveTo(3f, 10f); verticalLineTo(5f); horizontalLineTo(8f)
        moveTo(16f, 5f); horizontalLineTo(21f); verticalLineTo(10f)
        moveTo(21f, 14f); verticalLineTo(19f); horizontalLineTo(16f)
        moveTo(8f, 19f); horizontalLineTo(3f); verticalLineTo(14f)
    }
    val ExitFullscreen = glyph("ExitFullscreen") {
        moveTo(3f, 9f); horizontalLineTo(8f); verticalLineTo(4f)
        moveTo(16f, 4f); verticalLineTo(9f); horizontalLineTo(21f)
        moveTo(21f, 15f); horizontalLineTo(16f); verticalLineTo(20f)
        moveTo(8f, 20f); verticalLineTo(15f); horizontalLineTo(3f)
    }
    val Play = glyph("Play", solid = true) { triangle() }
    val PlayOutline = glyph("PlayOutline") { triangle() }
    val Download: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.ic_tab_download)
    val Comment: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.ic_comment)
    val Share: ImageVector @Composable get() = ImageVector.vectorResource(R.drawable.ic_send)
}
