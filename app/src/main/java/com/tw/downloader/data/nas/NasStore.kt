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

    /** Null until the first save: the caller then adopts the existing connections. */
    fun loadProfile(): NasProfile? {
        val raw = prefs.getString(KEY_PROFILE, null) ?: return null
        val profile = runCatching { configJson.decodeFromString<NasProfile>(raw) }.getOrNull() ?: return null
        val encrypted = prefs.getString(KEY_PROFILE_SECRET, null) ?: return profile
        return profile.copy(password = runCatching { cipher.decryptSecret(profile.binding(), encrypted) }.getOrDefault(""))
    }

    /** One commit, so an address change can never reach the connections without the profile or the reverse. */
    fun saveConnections(connections: List<NasConnection>, changed: Set<String>, profile: NasProfile? = null) {
        val editor = prefs.edit()
        // The list as it was before this version first touched it. It holds no passwords.
        val previous = prefs.getString(KEY_CONNECTIONS, null)
        if (previous != null && !prefs.contains(KEY_BACKUP)) editor.putString(KEY_BACKUP, previous)
        editor.putString(KEY_CONNECTIONS, configJson.encodeToString(connections))
        changed.forEach { id ->
            val connection = connections.firstOrNull { it.id == id }
            if (connection != null && connection.rememberPassword && connection.password.isNotEmpty()) {
                editor.putString(secret(id), cipher.encrypt(connection))
            } else editor.remove(secret(id))
        }
        if (profile != null) {
            editor.putString(KEY_PROFILE, configJson.encodeToString(profile))
            if (profile.passwordSaved && profile.password.isNotEmpty()) {
                editor.putString(KEY_PROFILE_SECRET, cipher.encryptSecret(profile.binding(), profile.password))
            } else editor.remove(KEY_PROFILE_SECRET)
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
        const val KEY_BACKUP = "nas_connections.v1"
        const val KEY_PROFILE = "nas_profile"
        const val KEY_PROFILE_SECRET = "nas_profile_secret"
        const val KEY_SELECTED_ID = "nas_selected_id"
    }
}