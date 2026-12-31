package com.tw.downloader.viewmodel

import com.tw.downloader.data.model.MediaItem
import com.tw.downloader.data.model.VideoEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadCandidatesTest {
    private fun liked(id: String, src: String = "https://media.invalid/$id.mp4") = VideoEntry(id, src, title = "liked $id")

    @Test fun likesBatchFiltersLocalNasInvalidAndAlreadyDownloadedByAlias() {
        val exact = liked("feed")
        val alternate = liked("multi", "https://other.invalid/alternative.mp4")
        val feed = listOf(MediaItem(exact.id, exact.src, title = "feed metadata"), MediaItem(alternate.id, "https://media.invalid/main.mp4"))
        val candidates = downloadCandidates(listOf(
            exact, alternate, liked("only-liked"), liked("local", "content://app/video/1").copy(isLocal = true),
            liked("nas").copy(isNas = true), liked("bad", "https://"), liked("no-url", ""), liked(""),
            liked("new-id").copy(urlCd = "previous-id"),
        ), feed) { _, alias -> alias == "previous-id" }
        assertEquals(listOf(exact.id, alternate.id, "only-liked"), candidates.map { it.id })
        assertEquals(listOf("feed metadata", alternate.title, "liked only-liked"), candidates.map { it.title })
        assertEquals(alternate.src, candidates[1].url)
    }
}
