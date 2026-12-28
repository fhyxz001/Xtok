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
internal class PlaybackStore(context: Context) {
    private val prefs = context.getSharedPreferences("playback_settings", Context.MODE_PRIVATE)
    private val file = AtomicFile(context.noBackupFilesDir.resolve("playback.json"))
    private val json = Json { ignoreUnknownKeys = true }
    private val changes = Channel<PlaybackHistory.Snapshot>(Channel.CONFLATED)
    val history = PlaybackHistory { changes.trySend(it) }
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
