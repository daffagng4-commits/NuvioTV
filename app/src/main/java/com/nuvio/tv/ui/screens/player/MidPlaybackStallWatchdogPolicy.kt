package com.nuvio.tv.ui.screens.player

internal const val MID_PLAYBACK_STALL_THRESHOLD_MS = 15_000L
internal const val MID_PLAYBACK_STALL_MIN_BUFFER_GROWTH_MS = 1_500L
internal const val MID_PLAYBACK_STALL_MIN_POSITION_ADVANCE_MS = 500L

internal enum class StallWatchdogAction {
    NONE,
    AUTO_SWITCH_EASY_MODE,
    SHOW_MANUAL_PILL_ORI_MODE,
}

/**
 * Pure state machine tracking mid-playback buffering stalls after the first frame.
 * Ignores live playback, pre-first-frame startup, paused/seeking states, and open dialogs.
 */
internal class MidPlaybackStallTracker {
    private var stallStartedAtMs: Long = -1L
    private var baselinePositionMs: Long = -1L
    private var baselineBufferedMs: Long = -1L
    private var triggeredForCurrentStall: Boolean = false

    fun evaluate(
        hasRenderedFirstFrame: Boolean,
        isLive: Boolean,
        playWhenReady: Boolean,
        isBuffering: Boolean,
        isSeeking: Boolean,
        hasBlockingDialogOpen: Boolean,
        hasError: Boolean,
        currentPositionMs: Long,
        bufferedPositionMs: Long,
        easyModeEnabled: Boolean,
        nowElapsedMs: Long,
    ): StallWatchdogAction {
        val eligible = hasRenderedFirstFrame &&
            !isLive &&
            playWhenReady &&
            isBuffering &&
            !isSeeking &&
            !hasBlockingDialogOpen &&
            !hasError
        if (!eligible) {
            reset()
            return StallWatchdogAction.NONE
        }

        if (stallStartedAtMs < 0L) {
            stallStartedAtMs = nowElapsedMs
            baselinePositionMs = currentPositionMs
            baselineBufferedMs = bufferedPositionMs
            triggeredForCurrentStall = false
            return StallWatchdogAction.NONE
        }

        val bufferGrew = (bufferedPositionMs - baselineBufferedMs) >= MID_PLAYBACK_STALL_MIN_BUFFER_GROWTH_MS
        val positionAdvanced = (currentPositionMs - baselinePositionMs) >= MID_PLAYBACK_STALL_MIN_POSITION_ADVANCE_MS
        if (bufferGrew || positionAdvanced) {
            stallStartedAtMs = nowElapsedMs
            baselinePositionMs = currentPositionMs
            baselineBufferedMs = bufferedPositionMs
            triggeredForCurrentStall = false
            return StallWatchdogAction.NONE
        }

        val stalledMs = (nowElapsedMs - stallStartedAtMs).coerceAtLeast(0L)
        if (stalledMs < MID_PLAYBACK_STALL_THRESHOLD_MS) {
            return StallWatchdogAction.NONE
        }

        return if (easyModeEnabled) {
            if (triggeredForCurrentStall) {
                StallWatchdogAction.NONE
            } else {
                triggeredForCurrentStall = true
                StallWatchdogAction.AUTO_SWITCH_EASY_MODE
            }
        } else {
            triggeredForCurrentStall = true
            StallWatchdogAction.SHOW_MANUAL_PILL_ORI_MODE
        }
    }

    fun reset() {
        stallStartedAtMs = -1L
        baselinePositionMs = -1L
        baselineBufferedMs = -1L
        triggeredForCurrentStall = false
    }
}
