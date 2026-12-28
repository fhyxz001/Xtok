package com.tw.downloader.utils

import java.text.SimpleDateFormat
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Formatting helpers mirroring reference project frontend/src/utils/format.ts.
 */
object FormatUtils {

    fun likeLabel(favorite: Long?, liked: Boolean): String =
        favorite?.let { fmtCount(it + if (liked) 1L else 0L) } ?: if (liked) "已赞" else "点赞"

    fun fmtCount(n: Long?): String {
        if (n == null || n < 0L) return "0"
        return when {
            n >= 100_000_000L -> String.format(Locale.US, "%.1f亿", n / 100_000_000.0)
            n >= 10_000L -> String.format(Locale.US, "%.1f万", n / 10_000.0)
            else -> n.toString()
        }
    }

    fun fmtDuration(seconds: Long?): String {
        if (seconds == null || seconds <= 0L) return ""
        val h = seconds / 3600L
        val m = (seconds % 3600L) / 60L
        val s = seconds % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun fmtDurationMs(ms: Long): String {
        if (ms <= 0L) return "00:00"
        return fmtDuration(ms / 1000L).ifEmpty { "00:00" }
    }

    fun fmtRelativeTime(iso: String?): String {
        val ts = parseTimestampMs(iso) ?: return ""
        val diffSec = (System.currentTimeMillis() - ts) / 1000L
        return when {
            diffSec < 0L -> ""
            diffSec < 60L -> "刚刚"
            diffSec < 3600L -> "${diffSec / 60L}分钟前"
            diffSec < 86_400L -> "${diffSec / 3600L}小时前"
            diffSec < 86_400L * 30L -> "${diffSec / 86_400L}天前"
            else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ts))
        }
    }

    fun parseTimestampMs(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        // ISO-8601 instant or offset date-time
        try {
            return Instant.parse(text).toEpochMilli()
        } catch (_: Exception) {
        }
        try {
            return OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (_: Exception) {
        }
        // Fallback common formats like "yyyy-MM-dd HH:mm:ss" or "yyyy-MM-dd"
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd",
        )
        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getDefault()
                }
                val parsed = sdf.parse(text)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun fmtFileSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    fun safeHttpUrl(url: String?): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            null
        }
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
        return cleaned.ifEmpty { "video_${System.currentTimeMillis()}" }.take(80)
    }

    fun nowText(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
