package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.iptv.XtreamStreamFormat
import com.nuvio.tv.core.iptv.XtreamUrlBuilder

data class LiveReconnectDecision(
    val shouldRetry: Boolean,
    val attemptNumber: Int = 0,
    val maxAttempts: Int = IptvLiveReconnectPolicy.MAX_RETRIES,
    val delayMs: Long = 0L,
    val switchToMpegTsFallback: Boolean = false,
)

object IptvLiveReconnectPolicy {
    const val MAX_RETRIES = 3
    val BACKOFF_DELAYS_MS = longArrayOf(1_500L, 3_000L, 5_000L)

    fun evaluate(
        isIptvLiveSession: Boolean,
        attemptsSoFar: Int,
        currentStreamUrl: String,
        isUserPaused: Boolean,
        isInBackground: Boolean,
    ): LiveReconnectDecision {
        if (!isIptvLiveSession || isUserPaused || isInBackground) {
            return LiveReconnectDecision(shouldRetry = false)
        }
        if (attemptsSoFar < 0 || attemptsSoFar >= MAX_RETRIES) {
            return LiveReconnectDecision(shouldRetry = false)
        }
        val attemptNumber = attemptsSoFar + 1
        val delayMs = BACKOFF_DELAYS_MS.getOrElse(attemptsSoFar) { BACKOFF_DELAYS_MS.last() }
        val canSwapToTs = attemptNumber == MAX_RETRIES &&
            XtreamUrlBuilder.swapLiveStreamFormat(currentStreamUrl, XtreamStreamFormat.MPEG_TS) != null
        return LiveReconnectDecision(
            shouldRetry = true,
            attemptNumber = attemptNumber,
            maxAttempts = MAX_RETRIES,
            delayMs = delayMs,
            switchToMpegTsFallback = canSwapToTs,
        )
    }

    fun buildNextUrl(
        currentStreamUrl: String,
        decision: LiveReconnectDecision,
    ): String {
        if (!decision.switchToMpegTsFallback) return currentStreamUrl
        return XtreamUrlBuilder.swapLiveStreamFormat(currentStreamUrl, XtreamStreamFormat.MPEG_TS)
            ?: currentStreamUrl
    }
}
