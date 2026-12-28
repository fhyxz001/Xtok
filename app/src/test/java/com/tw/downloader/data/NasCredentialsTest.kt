package com.tw.downloader.data

import com.tw.downloader.data.nas.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator

class NasCredentialsTest {
    private val json = Json { encodeDefaults = true }
    private val server = NasConnection("id", "home", NasProtocol.SMB, "server", 445,
        username = "alice", password = "example-test-only", passwordRequired = true)

    @Test fun legacyPasswordIsReadableButNeverSerializedOrDisplayed() {
        val old = """[{"id":"id","name":"home","protocol":"SMB","host":"server","port":445,"username":"alice","password":"example-test-only"}]"""
        val loaded = legacyConnections(old).single()
        assertEquals(server, loaded)
        val encoded = json.encodeToString(loaded)
        assertFalse(encoded.contains("\"password\":"))
        assertFalse(encoded.contains(server.password))
        assertFalse(loaded.toString().contains(server.password))
        val metadata = Json.decodeFromString<NasConnection>(encoded)
        assertTrue(metadata.needsPassword)
        assertEquals(server.sourceKey(), metadata.sourceKey())
    }

    @Test fun unchangedBlankEditRetainsSecretButChangedServerRequiresReentry() {
        val edit = server.copy(name = "alias", password = "")
        assertEquals(server.password, edit.withEditedPassword(server, false)?.password)
        assertNull(edit.copy(host = "other").withEditedPassword(server, false))
        assertNull(edit.copy(username = "bob").withEditedPassword(server, false))
        assertEquals("", edit.withEditedPassword(server, true)?.password)
        assertFalse(edit.withEditedPassword(server, true)!!.passwordRequired)
        val temporary = edit.copy(rememberPassword = false).withEditedPassword(server, false)!!
        assertEquals(server.password, temporary.password)
        val restored = Json.decodeFromString<NasConnection>(Json.encodeToString(temporary))
        assertFalse(restored.rememberPassword)
        assertTrue(restored.needsPassword)
    }

    @Test fun encryptsWithFreshIvAndAuthenticatesOriginalServerAndAccount() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val cipher = NasCipher { key }
        val encrypted = cipher.encrypt(server)
        assertNotEquals(encrypted, cipher.encrypt(server))
        val metadata = server.copy(password = "")
        assertEquals(server.password, cipher.decrypt(metadata, encrypted))
        assertTrue(runCatching { cipher.decrypt(metadata.copy(host = "other"), encrypted) }.isFailure)
        assertTrue(runCatching { cipher.decrypt(metadata.copy(username = "other"), encrypted) }.isFailure)
    }
}
