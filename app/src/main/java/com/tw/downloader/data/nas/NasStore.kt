package com.tw.downloader.data.nas

import android.content.Context
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persists NAS connections in the same SharedPreferences file used by MediaRepository.
 */
class NasStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("tw_downloader", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun loadConnections(): List<NasConnection> = runCatching {
        val raw = prefs.getString(KEY_CONNECTIONS, null) ?: return emptyList()
        json.decodeFromString<List<NasConnection>>(raw)
    }.getOrDefault(emptyList())

    fun saveConnections(connections: List<NasConnection>) {
        prefs.edit().putString(KEY_CONNECTIONS, json.encodeToString(connections)).apply()
    }

    fun loadSelectedId(): String = prefs.getString(KEY_SELECTED_ID, "").orEmpty()

    fun saveSelectedId(id: String) {
        prefs.edit().putString(KEY_SELECTED_ID, id).apply()
    }

    private companion object {
        const val KEY_CONNECTIONS = "nas_connections"
        const val KEY_SELECTED_ID = "nas_selected_id"
    }
}
