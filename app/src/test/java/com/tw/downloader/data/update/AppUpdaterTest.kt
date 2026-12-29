package com.tw.downloader.data.update

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AppUpdaterTest {
    private val sampleJson = """
        {
          "tag_name": "v2026.12.29.23-abc1234",
          "body": "## Xtok 2026.12.29.23\n\n**版本号**: 2026.12.29.23 (build 23)\n\n### 安装说明\n下载安装\n\n### 更新内容\nfeat: 优化更新与数据源\n\n---\n*构建自 `abc1234`*",
          "assets": [
            {
              "name": "Xtok-2026.12.29.23.apk",
              "browser_download_url": "https://github.com/fhyxz001/twAndroid/releases/download/v2026.12.29.23-abc1234/Xtok-2026.12.29.23.apk",
              "size": 7712345,
              "digest": "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
            }
          ]
        }
    """.trimIndent()

    @Test fun validatesCustomMirrorAndStripsTrailingSlash() {
        assertEquals("https://mirror.example.com", AppUpdater.normalizeCustomMirror("  https://mirror.example.com///  "))
        assertEquals("https://mirror.example.com/sub", AppUpdater.normalizeCustomMirror("https://mirror.example.com/sub/"))
        assertNull(AppUpdater.normalizeCustomMirror("http://mirror.example.com"))
        assertNull(AppUpdater.normalizeCustomMirror("mirror.example.com"))
        assertNull(AppUpdater.normalizeCustomMirror("https://user:pass@mirror.example.com"))
        assertNull(AppUpdater.normalizeCustomMirror("https://mirror.example.com?x=1"))
        assertNull(AppUpdater.normalizeCustomMirror(""))
    }

    @Test fun buildsExactApiAndDownloadOrdersDeduped() {
        assertEquals(
            listOf("https://gh-proxy.com", "https://gh-proxy.org", ""),
            AppUpdater.buildApiOrder(MirrorSelection(MIRROR_AUTO)),
        )
        assertEquals(
            listOf("https://tvv.tw", "https://gh-proxy.com", "https://gh-proxy.org", ""),
            AppUpdater.buildApiOrder(MirrorSelection("https://tvv.tw")),
        )
        assertEquals(
            listOf("https://my.mirror", "https://gh-proxy.com", "https://gh-proxy.org", ""),
            AppUpdater.buildApiOrder(MirrorSelection(MIRROR_CUSTOM, "https://my.mirror")),
        )
        assertEquals(
            listOf("", "https://gh-proxy.com", "https://gh-proxy.org"),
            AppUpdater.buildApiOrder(MirrorSelection(MIRROR_DIRECT)),
        )
        assertEquals(
            listOf("https://tvv.tw") + BUILTIN_MIRRORS.filter { it != "https://tvv.tw" } + listOf(""),
            AppUpdater.buildDownloadOrder(MirrorSelection("https://tvv.tw")),
        )
        assertEquals(
            listOf("https://gh-proxy.com/$LATEST_RELEASE_API_URL"),
            listOf(AppUpdater.buildMirroredUrl("https://gh-proxy.com/", LATEST_RELEASE_API_URL)),
        )
        assertEquals(
            LATEST_RELEASE_API_URL,
            AppUpdater.buildMirroredUrl("", LATEST_RELEASE_API_URL),
        )
    }

    @Test fun parsesReleaseAndExtractsBuildAndNotes() {
        val info = AppUpdater.parseLatestRelease(sampleJson)
        assertEquals("v2026.12.29.23-abc1234", info.tagName)
        assertEquals("2026.12.29.23", info.versionName)
        assertEquals(23L, info.buildNumber)
        assertEquals("feat: 优化更新与数据源", info.notes)
        assertEquals(7712345L, info.apk.sizeBytes)
        assertEquals(
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            info.apk.sha256Hex,
        )

        assertTrue(AppUpdater.isRemoteNewer(info, 22L, "2026.12.29.22"))
        assertFalse(AppUpdater.isRemoteNewer(info, 23L, "2026.12.29.23"))
        assertFalse(AppUpdater.isRemoteNewer(info, 24L, "2026.12.29.24"))

        // Fallback to numeric versionName segments when (build N) is absent
        val noBuild = info.copy(buildNumber = null, versionName = "2026.12.30.1")
        assertTrue(AppUpdater.isRemoteNewer(noBuild, 999L, "2026.12.29.22"))
        assertFalse(AppUpdater.isRemoteNewer(noBuild, 1L, "2026.12.30.1"))
    }

    @Test fun rejectsHtmlOrIncompleteResponses() {
        assertThrows(IOException::class.java) { AppUpdater.parseLatestRelease("<html>error</html>") }
        assertThrows(IOException::class.java) { AppUpdater.parseLatestRelease("""{"tag_name":"v1"}""") }
        assertThrows(IOException::class.java) { AppUpdater.parseLatestRelease("""{"assets":[]}""") }
        assertThrows(IOException::class.java) { AppUpdater.parseLatestRelease("""{"tag_name":"v1","assets":[]}""") }
    }
}
