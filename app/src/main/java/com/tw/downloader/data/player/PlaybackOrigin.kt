package com.tw.downloader.data.player

/** Where the bytes of a video really come from, judged by the address being played and not by how it was found. */
internal enum class PlaybackOrigin(val label: String) {
    PHONE("手机文件"), NAS_FILE("NAS 文件"), NAS_COPY("NAS 副本"), NAS_RELAY("NAS 中转"), ONLINE("原站")
}

/** [nasEntry]: the video was opened from a NAS folder, so its own address is a NAS address. */
internal fun playbackOrigin(address: String, nasEntry: Boolean = false): PlaybackOrigin {
    val scheme = address.substringBefore(':', "").lowercase()
    return when {
        address.startsWith('/') || scheme == "file" || scheme == "content" -> PlaybackOrigin.PHONE
        nasEntry || scheme == "smb" -> PlaybackOrigin.NAS_FILE
        "/api/xtok/relay" in address -> PlaybackOrigin.NAS_RELAY
        "/api/xtok/" in address -> PlaybackOrigin.NAS_COPY
        else -> PlaybackOrigin.ONLINE
    }
}

/**
 * Preview frames are free from the phone, and from the NAS on a network without a data cap. Anything else may
 * only show what has been stored on the way: an uncached source would fetch the same part again.
 */
internal fun scrubFrames(origin: PlaybackOrigin?, cached: Boolean, unmetered: Boolean, privateMode: Boolean = false): ScrubFrames = when {
    privateMode -> ScrubFrames.NONE
    origin == null || origin == PlaybackOrigin.NAS_RELAY -> ScrubFrames.NONE
    origin == PlaybackOrigin.PHONE -> ScrubFrames.ANY
    origin == PlaybackOrigin.NAS_FILE || origin == PlaybackOrigin.NAS_COPY ->
        if (unmetered) ScrubFrames.ANY else if (cached) ScrubFrames.CACHED else ScrubFrames.NONE
    origin == PlaybackOrigin.ONLINE -> if (cached) ScrubFrames.CACHED else ScrubFrames.NONE
    else -> ScrubFrames.NONE
}
