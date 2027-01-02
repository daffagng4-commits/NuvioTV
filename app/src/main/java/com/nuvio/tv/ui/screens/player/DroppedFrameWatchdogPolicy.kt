package com.nuvio.tv.ui.screens.player

object DroppedFrameWatchdogPolicy {
    const val SETTLE_GRACE_MS = 3_000L
    const val ROLLING_WINDOW_MS = 6_000L
    const val SEVERE_DROPPED_FRAMES_THRESHOLD = 18
    const val MIN_REPORT_COUNT = 2
    const val AUTO_DISMISS_TIMEOUT_MS = 12_000L
}

class DroppedFrameWatchdogTracker {
    private data class Sample(
        val elapsedMs: Long,
        val droppedFrames: Int,
    )

    private val samples = ArrayDeque<Sample>()
    private var settleUntilElapsedMs: Long = 0L
    private var triggeredStreamUrl: String? = null

    fun reset(
        streamUrl: String? = null,
        nowElapsedMs: Long = 0L,
    ) {
        samples.clear()
        settleUntilElapsedMs = nowElapsedMs + DroppedFrameWatchdogPolicy.SETTLE_GRACE_MS
        if (streamUrl == null || streamUrl != triggeredStreamUrl) {
            triggeredStreamUrl = null
        }
    }

    fun onPlaybackStartedOrSeeked(nowElapsedMs: Long) {
        samples.clear()
        settleUntilElapsedMs = nowElapsedMs + DroppedFrameWatchdogPolicy.SETTLE_GRACE_MS
    }

    fun recordDroppedFrames(
        streamUrl: String,
        droppedFrames: Int,
        isLive: Boolean,
        isPlaying: Boolean,
        isBuffering: Boolean,
        isSeeking: Boolean,
        isMpvEngine: Boolean,
        nowElapsedMs: Long,
    ): Boolean {
        if (droppedFrames <= 0) return false
        if (streamUrl.isBlank()) return false
        if (isLive || !isPlaying || isBuffering || isSeeking || isMpvEngine) return false
        if (triggeredStreamUrl == streamUrl) return false
        if (nowElapsedMs < settleUntilElapsedMs) return false

        val windowStart = nowElapsedMs - DroppedFrameWatchdogPolicy.ROLLING_WINDOW_MS
        while (samples.isNotEmpty() && samples.first().elapsedMs < windowStart) {
            samples.removeFirst()
        }
        samples.addLast(Sample(elapsedMs = nowElapsedMs, droppedFrames = droppedFrames))

        val totalDropped = samples.sumOf { it.droppedFrames }
        if (samples.size >= DroppedFrameWatchdogPolicy.MIN_REPORT_COUNT &&
            totalDropped >= DroppedFrameWatchdogPolicy.SEVERE_DROPPED_FRAMES_THRESHOLD
        ) {
            triggeredStreamUrl = streamUrl
            samples.clear()
            return true
        }
        return false
    }
}
