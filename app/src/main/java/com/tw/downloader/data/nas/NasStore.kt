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

/** Present even after disconnect: never fall back to the pre-migration file after the first switch. */
internal const val SERVICE_STORED = "service_stored"

/** Verified, in-memory change. Only the sealed token is handed to the store. */
internal class ServiceMove(val next: NasEndpoint?, val caps: NasCapabilities, val version: Int)

/** Configuration and individual encrypted secrets use distinct keys in a single atomic commit. */
internal class NasStore(context: Context) {
    private val legacy = context.getSharedPreferences("tw_downloader", Context.MODE_PRIVATE)
    private val downloads = context.getSharedPreferences("xtok_remote_download", Context.MODE_PRIVATE)
    private val prefs = context.getSharedPreferences("nas_private", Context.MODE_PRIVATE)
    private val cipher = NasCipher()

    fun serviceValue(key: String): String? = if (prefs.contains(SERVICE_STORED)) prefs.getString("service.$key", null)
        else downloads.getString(key, null)

    fun updateServiceInfo(name: String, capabilities: String) {
        if (prefs.contains(SERVICE_STORED)) {
            prefs.edit().putString("service.name", name).putString("service.capabilities", capabilities).apply()
        } else downloads.edit().putString("name", name).putString("capabilities", capabilities).apply()
    }

    fun saveService(values: Map<String, String?>) {
        check(SERVICE_STORED in values)
        commit(values)
    }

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
                // A keystore that cannot answer should not make other servers uneditable or erase their credentials.
                val password = runCatching { cipher.decrypt(config, encrypted) }.getOrNull()
                config.copy(password = password.orEmpty(), passwordRequired = true, locked = password == null)
            }
        }
    }

    /** Null until the first save: the caller then adopts the existing connections. */
    fun loadProfile(): NasProfile? {
        val raw = prefs.getString(KEY_PROFILE, null) ?: return null
        val profile = configJson.decodeFromString<NasProfile>(raw)
        val encrypted = prefs.getString(KEY_PROFILE_SECRET, null) ?: return profile
        val password = runCatching { cipher.decryptSecret(profile.binding(), encrypted) }.getOrNull()
        return profile.copy(password = password.orEmpty(), locked = password == null)
    }

    /**
     * One commit, so an address change can never reach the connections without the profile or the reverse.
     * [service] is already verified and sealed. No second journal or crash recovery window between files.
     */
    fun saveConnections(connections: List<NasConnection>, changed: Set<String>, profile: NasProfile? = null,
                        service: Map<String, String?> = emptyMap()) {
        val values = service.toMutableMap()
        // The list as it was before this version first touched it. It holds no passwords.
        val previous = prefs.getString(KEY_CONNECTIONS, null)
        if (previous != null && !prefs.contains(KEY_BACKUP)) values[KEY_BACKUP] = previous
        values[KEY_CONNECTIONS] = configJson.encodeToString(connections)
        changed.forEach { id ->
            val connection = connections.firstOrNull { it.id == id }
            check(connection?.locked != true)
            values[secret(id)] = connection?.takeIf { it.rememberPassword && it.password.isNotEmpty() }?.let { cipher.encrypt(it) }
        }
        if (profile != null) {
            values[KEY_PROFILE] = configJson.encodeToString(profile)
            if (!profile.locked) {
                values[KEY_PROFILE_SECRET] = if (profile.passwordSaved) {
                    check(profile.password.isNotEmpty())
                    cipher.encryptSecret(profile.binding(), profile.password)
                } else null
            }
        }
        commit(values)
    }

    private fun commit(values: Map<String, String?>) {
        // SharedPreferences updates its memory image even when commit returns false. Undo only our own keys.
        fun write(entries: Map<String, String?>): Boolean {
            val editor = prefs.edit()
            entries.forEach { (key, value) -> editor.putString(key, value) }
            return editor.commit()
        }
        val before = values.keys.associateWith { prefs.getString(it, null) }
        if (!write(values)) {
            write(before)
            error("无法保存 NAS 配置")
        }
        // The marker prevents fallback even if the app stops before cleanup. Keep preferences and pending IDs.
        if (SERVICE_STORED in values) runCatching {
            downloads.edit().remove("address").remove("secret").remove("link").remove("name").remove("capabilities").apply()
        }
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
