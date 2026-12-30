package com.nuvio.tv.ui.screens.player

internal const val SHORT_ERROR_VIDEO_MAX_DURATION_MS = 90_000L
internal const val SHORT_PLACEHOLDER_MAX_CONSECUTIVE_ATTEMPTS = 4
internal const val MIN_NON_SHORT_FILM_RUNTIME_MINUTES = 10

/**
 * Pure policy deciding whether a very short (< 90s) video clip should be treated
 * as a debrid/proxy error placeholder (e.g. an 8-second MP4 error message) and
 * trigger automatic failover to the next candidate stream.
 */
internal object ShortPlaceholderFailoverPolicy {
    private val FEATURE_CONTENT_TYPES = setOf("movie", "series", "tv")

    fun isShortErrorVideoDuration(durationMs: Long): Boolean =
        durationMs in 1L..SHORT_ERROR_VIDEO_MAX_DURATION_MS

    fun shouldAutoFailoverShortClip(
        durationMs: Long,
        contentType: String?,
        expectedRuntimeMinutes: Int?,
        isLive: Boolean,
        alreadyTriggeredForUrl: Boolean,
    ): Boolean {
        if (isLive || alreadyTriggeredForUrl) return false
        if (!isShortErrorVideoDuration(durationMs)) return false
        val normalizedType = contentType?.trim()?.lowercase() ?: return false
        if (normalizedType !in FEATURE_CONTENT_TYPES) return false
        if (expectedRuntimeMinutes != null && expectedRuntimeMinutes < MIN_NON_SHORT_FILM_RUNTIME_MINUTES) {
            return false
        }
        return true
    }
}
