package com.tw.downloader.data.local

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tw.downloader.viewmodel.PlaybackHistory
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.FileNotFoundException

/** App-owned, single writer: leaving a player cannot reorder a final save and a clear. */
internal class PlaybackStore(
    context: Context,
    private val onProgress: (PlaybackHistory.Record) -> Unit = {},
    private val onCleared: (List<PlaybackHistory.Record>) -> Unit = {},
) {
    private val prefs = context.getSharedPreferences("playback_settings", Context.MODE_PRIVATE)
    private val file = AtomicFile(context.noBackupFilesDir.resolve("playback.json"))
    private val json = Json { ignoreUnknownKeys = true }
    private val changes = Channel<PlaybackHistory.Snapshot>(Channel.CONFLATED)
    private var last = emptyList<PlaybackHistory.Record>()
    private var quiet = false
    val history = PlaybackHistory {
        changes.trySend(it)
        report(it)
    }
    var storageError by mutableStateOf(false)
        private set

    init {
        history.incognito = prefs.getBoolean("incognito", false)
        history.setPersistence(prefs.getBoolean("persist", true))
        CoroutineScope(Dispatchers.Main.immediate).launch {
            if (history.persistent) {
                try {
                    val snapshot = withContext(Dispatchers.IO) {
                        json.decodeFromString<PlaybackHistory.Snapshot>(file.readFully().decodeToString())
                    }
                    history.restore(snapshot)
                    last = history.records
                } catch (_: FileNotFoundException) {
                    // No saved history yet.
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    storageError = true
                }
            }
            for (snapshot in changes) {
                storageError = withContext(Dispatchers.IO) { runCatching { write(snapshot) }.isFailure }
            }
        }
    }

    // Saving is also the point where a watch checkpoint or a deliberate "clear" becomes known.
    private fun report(snapshot: PlaybackHistory.Snapshot) {
        val previous = last
        last = snapshot.records
        if (quiet) return
        val latest = snapshot.records.firstOrNull()
        when {
            latest != null -> if (latest !in previous) onProgress(latest)
            // Switching to "this session only" also empties the file, but is a choice about this device.
            snapshot.seen.isEmpty() && previous.isNotEmpty() && history.persistent -> onCleared(previous)
        }
    }

    private fun quietly(change: () -> Unit) {
        quiet = true
        try { change() } finally { quiet = false }
    }

    fun applySynced(record: PlaybackHistory.Record, watchedAt: Long, finished: Boolean) =
        quietly { history.applySynced(record, watchedAt, finished) }

    fun removeSynced(videoId: String) = quietly { history.removeSynced(videoId) }

    private fun write(snapshot: PlaybackHistory.Snapshot) {
        if (snapshot.records.isEmpty() && snapshot.seen.isEmpty()) {
            file.delete()
            check(!file.baseFile.exists())
            return
        }
        val stream = file.startWrite()
        try {
            stream.write(json.encodeToString(snapshot).encodeToByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun setIncognito(enabled: Boolean) {
        history.incognito = enabled
        prefs.edit().putBoolean("incognito", enabled).apply()
    }

    fun setPersistence(enabled: Boolean) {
        history.setPersistence(enabled)
        prefs.edit().putBoolean("persist", enabled).apply()
    }
}