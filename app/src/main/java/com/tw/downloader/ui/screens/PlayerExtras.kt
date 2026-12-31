package com.tw.downloader.ui.screens

import android.app.Activity
import android.app.PictureInPictureParams
import android.app.Presentation
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.util.Rational
import android.view.Display
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.tw.downloader.data.model.VideoEntry
import com.tw.downloader.data.repository.TimeMark
import com.tw.downloader.ui.components.AppIcons
import com.tw.downloader.ui.components.ActionRow
import com.tw.downloader.ui.components.ActionSheet
import com.tw.downloader.ui.theme.*
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.WaterfallViewModel

internal fun Activity.enterVideoPip(player: Player): Boolean {
    if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
    val size = player.videoSize
    val aspect = if (size.height > 0) (size.width.toFloat() / size.height).coerceIn(.43f, 2.38f) else 16f / 9f
    return runCatching {
        val bounds = android.graphics.Rect()
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational((aspect * 1000).toInt(), 1000))
        if (window.decorView.getGlobalVisibleRect(bounds)) params.setSourceRectHint(bounds)
        // Enter only on the explicit player action, never when backgrounding private content.
        if (android.os.Build.VERSION.SDK_INT >= 31) params.setAutoEnterEnabled(false)
        enterPictureInPictureMode(params.build())
    }.getOrDefault(false)
}

@Composable
internal fun TimeMarkSheet(vm: WaterfallViewModel, video: VideoEntry, player: Player, close: () -> Unit) {
    val key = video.likeKey
    val position = remember(key) { player.currentPosition.coerceAtLeast(0) }
    val marks = vm.library.state.marks[key].orEmpty()
    var note by remember(key) { mutableStateOf("") }
    ActionSheet("视频书签 · ${video.title}", close) {
        OutlinedTextField(note, { note = it.take(60) }, label = { Text("备注（可选）") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), singleLine = true)
        ActionRow(Icons.Rounded.BookmarkAdd, "保存当前时间点", ActionInk, FormatUtils.fmtDurationMs(position)) {
            val mark = TimeMark(position, note.trim().ifEmpty { "片段 ${marks.size + 1}" })
            vm.library.update { it.mark(key, mark) }
            note = ""
        }
        marks.forEach { mark ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    ActionRow(AppIcons.Play, mark.note, detail = FormatUtils.fmtDurationMs(mark.positionMs)) {
                        player.seekTo(mark.positionMs); close()
                    }
                }
                IconButton({ vm.library.update { it.mark(key, mark, remove = true) } }) {
                    Icon(Icons.Rounded.DeleteOutline, "删除书签")
                }
            }
        }
    }
}

@Composable
internal fun CastSheet(activity: Activity, active: Display?, select: (Display?) -> Unit, close: () -> Unit, message: (String) -> Unit) {
    val manager = activity.getSystemService(DisplayManager::class.java)
    fun screens() = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).toList()
    var displays by remember { mutableStateOf(screens()) }
    DisposableEffect(manager) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { displays = screens() }
            override fun onDisplayChanged(displayId: Int) { displays = screens() }
            override fun onDisplayRemoved(displayId: Int) { displays = screens() }
        }
        manager.registerDisplayListener(listener, null)
        onDispose { manager.unregisterDisplayListener(listener) }
    }
    ActionSheet("投屏", close) {
        if (active != null) ActionRow(Icons.Rounded.CastConnected, "停止投屏", detail = active.name) { select(null) }
        displays.forEach { display ->
            ActionRow(Icons.Rounded.Tv, display.name, detail = "仅投放视频") { select(display) }
        }
        ActionRow(Icons.Rounded.Cast, "连接无线显示器", detail = "系统投屏") {
            try { activity.startActivity(Intent(Settings.ACTION_CAST_SETTINGS)) }
            catch (_: Exception) { message("此设备未提供系统投屏入口") }
        }
        Text("连接后返回选择屏幕。仅支持镜像的设备会显示整个手机画面，请注意隐私。", color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(20.dp))
    }
}

/** Send only the decoded surface to the selected display, never a URL or credentials. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun CastSurface(activity: Activity, display: Display, player: Player, disconnect: () -> Unit) {
    DisposableEffect(activity, display, player) {
        val presentation = Presentation(activity, display)
        val view = PlayerView(presentation.context).apply { useController = false }
        presentation.setContentView(view)
        var disposed = false
        presentation.setOnDismissListener { if (!disposed) disconnect() }
        try {
            presentation.show()
            view.player = player
        } catch (_: WindowManager.InvalidDisplayException) { disconnect() }
        onDispose {
            disposed = true
            view.player = null
            presentation.dismiss()
        }
    }
}
