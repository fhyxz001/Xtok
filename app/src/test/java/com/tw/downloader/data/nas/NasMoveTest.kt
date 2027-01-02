package com.tw.downloader.data.nas

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.KeyGenerator

/** One address is shared by several connections. Moving it must lose nothing, and must not leak a password either. */
class NasMoveTest {
    private val webdav = NasConnection("dav", "DAV", NasProtocol.WEBDAV, "192.168.1.10", 5005, basePath = "video",
        username = "alice", password = "example-test-only", passwordRequired = true)
    private val smb = webdav.copy(id = "smb", name = "SMB", protocol = NasProtocol.SMB, port = 445)
    private val cloud = NasConnection("cloud", "Cloud", NasProtocol.WEBDAV, "cloud.example.com", 443, true, username = "bob",
        password = "another-example", passwordRequired = true)
    private val file = NasEntry("a/b.mp4", "b.mp4", false, 100, 42)

    @Test fun existingConnectionsAreGroupedWithoutBeingChanged() {
        val profile = adoptConnections(listOf(webdav, smb, cloud), "")
        assertEquals("192.168.1.10", profile.host)
        assertEquals(setOf("dav", "smb"), profile.linked)
        assertEquals(setOf("dav", "smb"), profile.shared)
        assertEquals("alice", profile.username)
        assertEquals(webdav.password, profile.password)
        assertFalse(profile.toString().contains(webdav.password))
        assertFalse(Json.encodeToString(profile).contains(webdav.password))
    }

    @Test fun theDownloadServiceAddressDecidesWhichNasIsMine() {
        val other = webdav.copy(id = "old", host = "192.168.1.99", username = "carol")
        assertEquals(setOf("old"), adoptConnections(listOf(webdav, smb, other), "192.168.1.99").linked)
        assertEquals(NasProfile(), adoptConnections(listOf(cloud), ""))
    }

    @Test fun aConnectionWithItsOwnAccountFollowsTheAddressOnly() {
        val own = smb.copy(username = "media", password = "own-example")
        val profile = adoptConnections(listOf(webdav, webdav.copy(id = "dav2"), own), "192.168.1.10")
        assertEquals(setOf("dav", "dav2", "smb"), profile.linked)
        assertEquals(setOf("dav", "dav2"), profile.shared)
    }

    @Test fun movingKeepsHistoryCacheAndArchiveKeys() {
        val profile = adoptConnections(listOf(webdav, smb, cloud), "")
        val moved = listOf(webdav, smb, cloud).moveLinked(profile, "192.168.1.20")
        assertEquals(listOf("192.168.1.20", "192.168.1.20", "cloud.example.com"), moved.map { it.host })
        assertEquals(listOf(webdav, smb, cloud).map { it.sourceKey() }, moved.map { it.sourceKey() })
        assertEquals(file.cacheKey(webdav), file.cacheKey(moved[0]))
        // A second move and a return to the first address still point at the same NAS.
        val again = moved[0].movedTo("192.168.1.30")
        assertEquals(webdav.sourceKey(), again.sourceKey())
        assertEquals(webdav, again.movedTo("192.168.1.10"))
    }

    @Test fun aMovedConnectionSurvivesARestart() {
        val moved = webdav.movedTo("192.168.1.20")
        val restored = Json.decodeFromString<NasConnection>(Json.encodeToString(moved))
        assertEquals("192.168.1.20", restored.host)
        assertEquals(webdav.sourceKey(), restored.sourceKey())
    }

    @Test fun aStoredPasswordOpensOnlyForTheAddressItWasConfirmedFor() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val cipher = NasCipher { key }
        val moved = webdav.movedTo("192.168.1.20")
        val before = cipher.encrypt(webdav)
        val after = cipher.encrypt(moved)
        assertEquals(webdav.password, cipher.decrypt(webdav, before))
        assertEquals(webdav.password, cipher.decrypt(moved, after))
        // Editing the address in the settings file is not enough to send the password somewhere else.
        assertTrue(runCatching { cipher.decrypt(moved, before) }.isFailure)
        assertTrue(runCatching { cipher.decrypt(moved.copy(host = "192.168.1.66"), after) }.isFailure)
    }

    @Test fun aNewAddressNeedsThePasswordAgainUnlessItIsTheSameDevice() {
        val blank = webdav.copy(host = "192.168.1.20", password = "")
        assertNull(blank.withEditedPassword(webdav, clear = false))
        val confirmed = webdav.movedTo("192.168.1.20").copy(password = "")
        assertNull(confirmed.withEditedPassword(webdav, clear = false))
        assertEquals(webdav.password, confirmed.withEditedPassword(webdav, clear = false, sameDevice = true)?.password)
        // "Same device" does not cover a different account or port.
        assertNull(confirmed.copy(username = "bob").withEditedPassword(webdav, clear = false, sameDevice = true))
    }

    @Test fun savedVideosAreOpenedAtTheCurrentAddress() {
        val moved = webdav.movedTo("192.168.1.20")
        assertEquals("http://192.168.1.20:5005/video/a%20b.mp4", moved.rebase("http://192.168.1.10:5005/video/a%20b.mp4"))
        assertEquals("smb-entry", smb.rebase("smb-entry"))
    }

    @Test fun newConnectionsUseWhatTheNasReports() {
        val profile = NasProfile("192.168.1.10", "alice", "example-test-only")
        val share = defaultConnection(NasProtocol.SMB, profile, "Home", NasServiceHint(445, share = "/media/", basePath = "/movies"), 445, false, 7)
        assertEquals("media/movies", share.basePath)
        assertEquals("192.168.1.10", share.host)
        assertTrue(share.passwordRequired)
        val dav = defaultConnection(NasProtocol.WEBDAV, profile.copy(username = "", password = ""), "", NasServiceHint(5006, true, "/video"), 5006, true, 7)
        assertEquals("video", dav.basePath)
        assertTrue(dav.useTls)
        assertFalse(dav.needsPassword)
        assertNotEquals(share.id, dav.id)
    }
}
