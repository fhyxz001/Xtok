package com.tw.downloader.data.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedPageTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(bytes: ByteArray) = folder.newFile().apply { writeBytes(bytes) }

    @Test fun webPagesAreNotSavedAsVideos() {
        assertTrue(file("<!DOCTYPE html><html>".toByteArray()).isTextPage())
        assertTrue(file("\n  <html>".toByteArray()).isTextPage())
        assertTrue(file("\uFEFF<html>".toByteArray()).isTextPage())
        assertTrue(file("""{"error":"verification required"}""".toByteArray()).isTextPage())
    }

    @Test fun videosPass() {
        assertFalse(file(byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray()).isTextPage())
        assertFalse(file(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())).isTextPage())
        assertFalse(file(ByteArray(0)).isTextPage())
    }
}
