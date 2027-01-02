package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class MidPlaybackStallWatchdogPolicyTest {

    @Test
    fun triggersEasyModeAutoSwitchOnlyAfter15SecondsWithoutGrowth() {
        val tracker = MidPlaybackStallTracker()
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(
                hasRenderedFirstFrame = true,
                isLive = false,
                playWhenReady = true,
                isBuffering = true,
                isSeeking = false,
                hasBlockingDialogOpen = false,
                hasError = false,
                currentPositionMs = 120_000L,
                bufferedPositionMs = 121_000L,
                easyModeEnabled = true,
                nowElapsedMs = 1_000L,
            ),
        )
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(
                hasRenderedFirstFrame = true,
                isLive = false,
                playWhenReady = true,
                isBuffering = true,
                isSeeking = false,
                hasBlockingDialogOpen = false,
                hasError = false,
                currentPositionMs = 120_000L,
                bufferedPositionMs = 121_500L,
                easyModeEnabled = true,
                nowElapsedMs = 15_500L,
            ),
        )
        assertEquals(
            StallWatchdogAction.AUTO_SWITCH_EASY_MODE,
            tracker.evaluate(
                hasRenderedFirstFrame = true,
                isLive = false,
                playWhenReady = true,
                isBuffering = true,
                isSeeking = false,
                hasBlockingDialogOpen = false,
                hasError = false,
                currentPositionMs = 120_000L,
                bufferedPositionMs = 121_500L,
                easyModeEnabled = true,
                nowElapsedMs = 16_000L,
            ),
        )
        // One-shot per stall so it cannot fire repeatedly before switching starts.
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(
                hasRenderedFirstFrame = true,
                isLive = false,
                playWhenReady = true,
                isBuffering = true,
                isSeeking = false,
                hasBlockingDialogOpen = false,
                hasError = false,
                currentPositionMs = 120_000L,
                bufferedPositionMs = 121_500L,
                easyModeEnabled = true,
                nowElapsedMs = 20_000L,
            ),
        )
    }

    @Test
    fun showsManualPillInOriModeAndResetsWhenBufferRecovers() {
        val tracker = MidPlaybackStallTracker()
        tracker.evaluate(true, false, true, true, false, false, false, 50_000L, 51_000L, false, 0L)
        assertEquals(
            StallWatchdogAction.SHOW_MANUAL_PILL_ORI_MODE,
            tracker.evaluate(true, false, true, true, false, false, false, 50_000L, 51_000L, false, 15_000L),
        )
        // Meaningful buffer growth resets the timer and hides the pill.
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(true, false, true, true, false, false, false, 50_000L, 53_000L, false, 16_000L),
        )
    }

    @Test
    fun ignoresLivePreFirstFramePausedSeekingAndDialogs() {
        val tracker = MidPlaybackStallTracker()
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(false, false, true, true, false, false, false, 0L, 0L, true, 30_000L),
        )
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(true, true, true, true, false, false, false, 0L, 0L, true, 30_000L),
        )
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(true, false, false, true, false, false, false, 10_000L, 10_000L, true, 30_000L),
        )
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(true, false, true, true, true, false, false, 10_000L, 10_000L, true, 30_000L),
        )
        assertEquals(
            StallWatchdogAction.NONE,
            tracker.evaluate(true, false, true, true, false, true, false, 10_000L, 10_000L, true, 30_000L),
        )
    }
}
