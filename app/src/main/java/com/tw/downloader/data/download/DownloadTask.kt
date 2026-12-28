package com.tw.downloader.data.download

import com.tw.downloader.data.model.MediaItem
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
internal data class DownloadTask(
    val item: MediaItem,
    val folder: String,
    val token: String = UUID.randomUUID().toString(),
    val paused: Boolean = false,
    val failure: String = "",
    val bytes: Long = 0,
    val total: Long = -1,
    val learn: Boolean = false,
) {
    val id get() = item.id
    val queued get() = !paused && failure.isEmpty()
}
