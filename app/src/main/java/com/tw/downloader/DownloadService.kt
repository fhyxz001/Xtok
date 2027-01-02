package com.tw.downloader

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.tw.downloader.data.download.DownloadStore
import com.tw.downloader.data.download.DownloadTask
import com.tw.downloader.data.local.SnapshotFile
import com.tw.downloader.data.model.toVideoEntry
import com.tw.downloader.utils.FormatUtils
import com.tw.downloader.viewmodel.DownloadQueue
import kotlinx.coroutines.*
import kotlinx.serialization.builtins.ListSerializer

internal class DownloadCenter(app: TwApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("download_options", Context.MODE_PRIVATE)
    private val journal = SnapshotFile(app.noBackupFilesDir.resolve("downloads.json"), ListSerializer(DownloadTask.serializer()))
    private val store = DownloadStore(app, app.repo) { task, uri ->
        app.archive.enqueue(uri)
        if (task.learn) app.recommendations.signal(task.item.toVideoEntry(), 10)
    }
    val queue = DownloadQueue(scope, { journal.read().orEmpty() }, journal::write, store::saveVideo, store::discard) {
        // Android refuses to start it from the background. Queued tasks are saved and continue when the app opens.
        try { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) }
        catch (_: IllegalStateException) { }
    }
    var wifiOnly by mutableStateOf(prefs.getBoolean("wifi", false))
        private set
    init { queue.configure(2, 2) }

    fun configure(limit: Int = queue.concurrency, retries: Int = queue.retries, wifi: Boolean = wifiOnly) {
        prefs.edit().putInt("limit", limit).putInt("retries", retries).putBoolean("wifi", wifi).apply()
        wifiOnly = wifi
        queue.configure(limit, retries)
    }
}

/** A service is started by an explicit user action or while the Activity is visible, never at boot. */
class DownloadService : Service() {
    private val center get() = (application as TwApp).downloadCenter
    private val queue get() = center.queue
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var monitor: Job? = null
    private var initialCompleted = 0
    private var active = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) { scope.launch { refreshNetwork() } }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { scope.launch { refreshNetwork() } }
    }

    override fun onBind(intent: Intent?) = null
    override fun onCreate() {
        super.onCreate()
        initialCompleted = queue.completed
        network.registerDefaultNetworkCallback(callback)
        scope.launch { snapshotFlow { center.wifiOnly }.collect { refreshNetwork() } }
    }

    private fun refreshNetwork() {
        if (!active) return
        val caps = network.getNetworkCapabilities(network.activeNetwork)
        val online = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!center.wifiOnly || caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        queue.serviceState(true, online)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(TwApp.NOTIFICATION_DOWNLOAD_BATCH, notification("准备下载…"))
        } catch (_: IllegalStateException) {
            // A sticky restart while the app is in the background may not go to the foreground. Crashing here
            // would only repeat, so wait for the next time the app opens.
            stopSelf()
            return START_NOT_STICKY
        }
        notifications.cancel(RESULT)
        monitor?.cancel()
        val command = when (intent?.action) {
            PAUSE -> queue.pause()
            RESUME -> queue.resume(start = false)
            else -> queue.restore(start = false)
        }
        monitor = scope.launch {
            command.join()
            active = true
            refreshNetwork()
            val archive = (application as TwApp).archive
            while ((queue.error.isEmpty() && (queue.pending || queue.busy)) || archive.active) {
                val detail = when {
                    archive.active && !queue.busy -> "正在归档到 NAS · ${archive.pending.size} 个待处理"
                    !queue.online -> if (center.wifiOnly) "等待 Wi-Fi" else "等待网络连接"
                    else -> "${queue.activeCount} 个下载中 · ${queue.percent}% · ${FormatUtils.fmtFileSize(queue.speed).ifBlank { "0 B" }}/s"
                }
                notify(TwApp.NOTIFICATION_DOWNLOAD_BATCH, notification(detail, PAUSE))
                delay(900)
            }
            detach()
            stopForeground(STOP_FOREGROUND_REMOVE)
            val paused = queue.tasks.count { it.paused }
            val failures = queue.tasks.count { it.failure.isNotEmpty() }
            val saved = queue.completed - initialCompleted
            val text = when {
                queue.error.isNotEmpty() -> queue.error
                paused > 0 -> "$paused 个任务已暂停"
                failures > 0 -> "已完成 $saved 个 · 失败 $failures 个"
                saved > 0 -> "已完成 $saved 个下载"
                else -> ""
            }
            if (text.isNotEmpty()) notify(RESULT, notification(text, if (paused > 0) RESUME else null))
            stopSelf(startId)
        }
        return START_STICKY
    }

    private fun notification(detail: String, action: String? = null): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val builder = NotificationCompat.Builder(this, TwApp.CHANNEL_DOWNLOAD)
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("下载中心").setContentText(detail)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
            .setSilent(true).setOnlyAlertOnce(true).setOngoing(action == PAUSE).setAutoCancel(action != PAUSE)
        if (action == PAUSE) builder.setProgress(100, queue.percent, !queue.online)
        if (action != null) {
            val command = Intent(this, DownloadService::class.java).setAction(action)
            builder.addAction(0, if (action == PAUSE) "全部暂停" else "继续下载",
                PendingIntent.getForegroundService(this, 0, command, flags))
        }
        return builder.build()
    }

    private fun notify(id: Int, message: Notification) {
        try { notifications.notify(id, message) } catch (_: SecurityException) { /* notifications disabled */ }
    }

    private fun detach() {
        active = false
        queue.serviceState(false, false)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        monitor?.cancel()
        detach() // Durable queued tasks will restart when the user returns.
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        network.unregisterNetworkCallback(callback)
        detach()
        super.onDestroy()
    }

    companion object {
        const val OPEN = "com.tw.downloader.DOWNLOADS"
        private const val PAUSE = "pause"
        private const val RESUME = "resume"
        private const val RESULT = 1003
    }
}
