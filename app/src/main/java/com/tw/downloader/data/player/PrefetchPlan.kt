package com.tw.downloader.data.player

internal const val MIB = 1024L * 1024L

/** One batch per stable page. A disabled plan never opens a network source. */
internal data class PrefetchPlan(val count: Int, val bytes: Long) {
    companion object {
        val OFF = PrefetchPlan(0, 0)

        fun choose(
            wifi: Boolean, metered: Boolean, downKbps: Int, restricted: Boolean, lowPower: Boolean,
            wifiOnly: Boolean, nas: Boolean, freeBytes: Long,
        ): PrefetchPlan {
            if (restricted || freeBytes < 256 * MIB || (!wifi && (wifiOnly || nas))) return OFF
            if (lowPower || metered || !wifi || downKbps in 1..4_999) return PrefetchPlan(1, MIB)
            if (nas) return PrefetchPlan(1, if (downKbps >= 20_000) 3 * MIB else MIB)
            return if (downKbps >= 30_000) PrefetchPlan(4, 3 * MIB) else PrefetchPlan(3, 2 * MIB)
        }

        fun cacheLimit(freeBytes: Long) = (freeBytes / 10).coerceIn(32 * MIB, 2048 * MIB)
    }
}
