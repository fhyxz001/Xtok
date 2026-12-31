package com.tw.downloader.data.nas

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

private val configJson = Json { ignoreUnknownKeys = true }

internal fun legacyConnections(raw: String): List<NasConnection> =
    configJson.parseToJsonElement(raw).jsonArray.map { element ->
        val password = element.jsonObject["password"]?.jsonPrimitive?.contentOrNull.orEmpty()
        configJson.decodeFromJsonElement<NasConnection>(element).copy(password = password, passwordRequired = password.isNotEmpty())
    }

/** Configuration and individual encrypted secrets use distinct keys in a single atomic commit. */
internal class NasStore(context: Context) {
    private val legacy = context.getSharedPreferences("tw_downloader", Context.MODE_PRIVATE)
    private val prefs = context.getSharedPreferences("nas_private", Context.MODE_PRIVATE)
    private val cipher = NasCipher()

    fun loadConnections(): List<NasConnection> {
        val old = legacy.getString(KEY_CONNECTIONS, null)
        if (old != null) {
            // A crash between commits leaves both copies. Never overwrite the migrated version.
            if (!prefs.contains(KEY_CONNECTIONS)) {
                val connections = legacyConnections(old)
                saveConnections(connections, connections.map { it.id }.toSet())
            }
            check(legacy.edit().remove(KEY_CONNECTIONS).commit())
        }
        val raw = prefs.getString(KEY_CONNECTIONS, null) ?: return emptyList()
        return configJson.decodeFromString<List<NasConnection>>(raw).map { config ->
            val encrypted = prefs.getString(secret(config.id), null)
            if (!config.rememberPassword || encrypted == null) config else {
                // A lost keystore key should not make other servers uneditable or erase their credentials.
                val password = runCatching { cipher.decrypt(config, encrypted) }.getOrDefault("")
                config.copy(password = password, passwordRequired = true)
            }
        }
    }

    fun saveConnections(connections: List<NasConnection>, changed: Set<String>) {
        val editor = prefs.edit().putString(KEY_CONNECTIONS, configJson.encodeToString(connections))
        changed.forEach { id ->
            val connection = connections.firstOrNull { it.id == id }
            if (connection != null && connection.rememberPassword && connection.password.isNotEmpty()) {
                editor.putString(secret(id), cipher.encrypt(connection))
            } else editor.remove(secret(id))
        }
        check(editor.commit())
    }

    // Store relative paths only, scoped to the server, account and base directory.
    fun pinnedFolders(source: String): Set<String> = prefs.getStringSet("pins.$source", null).orEmpty()
        .filterTo(sortedSetOf()) { it.isNotEmpty() && validNasPath(it) }

    fun savePins(source: String, folders: Set<String>) {
        prefs.edit().putStringSet("pins.$source", folders.toSet()).apply()
    }

    fun lastFolder(source: String): String = prefs.getString("last.$source", null)?.takeIf(::validNasPath).orEmpty()
    fun saveLastFolder(source: String, path: String) {
        if (validNasPath(path)) prefs.edit().putString("last.$source", path).apply()
    }
    fun forgetFolders(source: String) {
        prefs.edit().remove("pins.$source").remove("last.$source").apply()
    }
    fun forgetLastFolders() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("last.") }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun loadSelectedId(): String = legacy.getString(KEY_SELECTED_ID, "").orEmpty()
    fun saveSelectedId(id: String) { legacy.edit().putString(KEY_SELECTED_ID, id).apply() }

    private fun secret(id: String) = "encrypted_password.$id"
    private companion object {
        const val KEY_CONNECTIONS = "nas_connections"
        const val KEY_SELECTED_ID = "nas_selected_id"
    }
}
