package com.tw.downloader.data.repository

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverFileTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun failedWritePreservesPreviousCoverAndRemovesTemporaryFile() {
        val cover = folder.newFile("cover.jpg").apply { writeText("existing") }
        val failed = runCatching {
            cover.replaceAtomically { output ->
                output.write(42)
                error("write failed")
            }
        }
        assertTrue(failed.isFailure)
        assertTrue(runCatching { cover.replaceAtomically {} }.isFailure)
        assertEquals("existing", cover.readText())
        assertEquals(listOf(cover), folder.root.listFiles()!!.toList())
    }

    @Test fun completeWriteReplacesExistingCover() {
        val cover = folder.newFile("cover.jpg").apply { writeText("old") }
        cover.replaceAtomically { it.write("new".toByteArray()) }
        assertEquals("new", cover.readText())
        assertEquals(listOf(cover), folder.root.listFiles()!!.toList())
    }
}
