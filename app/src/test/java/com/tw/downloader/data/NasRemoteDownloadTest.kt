package com.tw.downloader.data

import com.tw.downloader.data.download.canDownloadOnNas
import com.tw.downloader.data.download.nasServiceAddress
import com.tw.downloader.data.model.VideoEntry
import org.junit.Assert.*
import org.junit.Test

class NasRemoteDownloadTest {
    @Test fun fillsNasPortForBareLanHost() {
        assertEquals("http://192.168.1.20:2617/", nasServiceAddress("192.168.1.20").toString())
        assertEquals("http://10.2.3.4:2000/", nasServiceAddress("10.2.3.4:2000").toString())
        assertEquals("https://nas.example.com/", nasServiceAddress("https://nas.example.com").toString())
    }

    @Test fun rejectsUntrustedHttpAndAmbiguousAddresses() {
        assertNull(nasServiceAddress("http://nas.example.com"))
        assertNull(nasServiceAddress("https://user:password@nas.example.com"))
        assertNull(nasServiceAddress("https://nas.example.com/api"))
        assertNull(nasServiceAddress("http://172.32.1.2:2617"))
    }

    @Test fun acceptsOnlySupportedPektinoMovie() {
        val video = VideoEntry(id = "good_id-1", src = "https://video.twimg.com/sample.mp4?tag=12", provider = "pektino")
        assertTrue(canDownloadOnNas(video))
        assertFalse(canDownloadOnNas(video.copy(isLocal = true)))
        assertFalse(canDownloadOnNas(video.copy(provider = "twiclip")))
        assertFalse(canDownloadOnNas(video.copy(src = "https://video.twimg.com/sample.m3u8")))
        assertFalse(canDownloadOnNas(video.copy(src = "https://video.twimg.com.example.com/sample.mp4")))
        assertFalse(canDownloadOnNas(video.copy(id = "invalid/id")))
    }
}
