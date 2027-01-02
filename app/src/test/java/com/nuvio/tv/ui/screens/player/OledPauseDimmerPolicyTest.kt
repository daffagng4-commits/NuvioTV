package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OledPauseDimmerPolicyTest {

    @Test
    fun activatesOnlyWhenEnabledPausedcontinuouslyWithoutBlockingModal() {
        assertEquals(90_000L, OledPauseDimmerPolicy.DEFAULT_TRIGGER_DELAY_MS)
        assertFalse(
            OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = false,
                isPlaying = false,
                isBuffering = false,
                hasError = false,
                hasRenderedFirstFrame = true,
                hasBlockingModalOpen = false,
                pausedElapsedMs = 120_000L,
            ),
        )
        assertFalse(
            OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = true,
                isPlaying = true,
                isBuffering = false,
                hasError = false,
                hasRenderedFirstFrame = true,
                hasBlockingModalOpen = false,
                pausedElapsedMs = 120_000L,
            ),
        )
        assertFalse(
            OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = true,
                isPlaying = false,
                isBuffering = false,
                hasError = false,
                hasRenderedFirstFrame = true,
                hasBlockingModalOpen = true,
                pausedElapsedMs = 120_000L,
            ),
        )
        assertFalse(
            OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = true,
                isPlaying = false,
                isBuffering = true,
                hasError = false,
                hasRenderedFirstFrame = true,
                hasBlockingModalOpen = false,
                pausedElapsedMs = 120_000L,
            ),
        )
        assertFalse(
            OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = true,
                isPlaying = false,
                isBuffering = false,
                hasError = false,
                hasRenderedFirstFrame = true,
                hasBlockingModalOpen = false,
                pausedElapsedMs = 89_999L,
            ),
        )
        assertTrue(
            OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = true,
                isPlaying = false,
                isBuffering = false,
                hasError = false,
                hasRenderedFirstFrame = true,
                hasBlockingModalOpen = false,
                pausedElapsedMs = 90_000L,
            ),
        )
    }

    @Test
    fun backKeyToWakeConsumesBothDownAndMatchingUpThenReleasesSubsequentBack() {
        val backKeyCode = 4

        val downResult = OledPauseDimmerPolicy.handleKeyEvent(
            dimmerActive = true,
            pendingConsumeKeyUpCode = null,
            keyCode = backKeyCode,
            isActionDown = true,
            isActionUp = false,
        )
        assertTrue(downResult.consumed)
        assertTrue(downResult.shouldWake)
        assertEquals(backKeyCode, downResult.nextPendingConsumeKeyUpCode)

        // Matching ACTION_UP arrives after dimmer state already flipped to false.
        val upResult = OledPauseDimmerPolicy.handleKeyEvent(
            dimmerActive = false,
            pendingConsumeKeyUpCode = downResult.nextPendingConsumeKeyUpCode,
            keyCode = backKeyCode,
            isActionDown = false,
            isActionUp = true,
        )
        assertTrue(upResult.consumed)
        assertFalse(upResult.shouldWake)
        assertNull(upResult.nextPendingConsumeKeyUpCode)

        // Subsequent Back press after wake works normally.
        val nextDown = OledPauseDimmerPolicy.handleKeyEvent(
            dimmerActive = false,
            pendingConsumeKeyUpCode = upResult.nextPendingConsumeKeyUpCode,
            keyCode = backKeyCode,
            isActionDown = true,
            isActionUp = false,
        )
        assertFalse(nextDown.consumed)
        assertFalse(nextDown.shouldWake)
    }
}
