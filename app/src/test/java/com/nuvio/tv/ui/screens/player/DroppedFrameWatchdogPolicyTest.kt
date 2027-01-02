package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.LibassRenderMode
import com.nuvio.tv.data.local.PlayerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DroppedFrameWatchdogPolicyTest {

    @Test
    fun libassRenderModeDefaultsToOverlayWhileHonoringStoredVideoEffect() {
        assertEquals(LibassRenderMode.OVERLAY, LibassRenderMode.DEFAULT)
        assertEquals(LibassRenderMode.OVERLAY, LibassRenderMode.fromStoredString(null))
        assertEquals(LibassRenderMode.OVERLAY, LibassRenderMode.fromStoredString("OVERLAY"))
        assertEquals(LibassRenderMode.VIDEO_EFFECT, LibassRenderMode.fromStoredString("VIDEO_EFFECT"))
        assertEquals(LibassRenderMode.OVERLAY, PlayerSettings().libassRenderMode)
    }

    @Test
    fun ignoresSettleGraceNormalBlipsAndSingleReports() {
        val tracker = DroppedFrameWatchdogTracker()
        tracker.reset(streamUrl = "http://cdn/movie.mkv", nowElapsedMs = 0L)

        // Within 3s settle grace window
        assertFalse(
            tracker.recordDroppedFrames(
                streamUrl = "http://cdn/movie.mkv",
                droppedFrames = 30,
                isLive = false,
                isPlaying = true,
                isBuffering = false,
                isSeeking = false,
                isMpvEngine = false,
                nowElapsedMs = 2_000L,
            ),
        )

        // Single large report after grace should NOT trigger alone
        assertFalse(
            tracker.recordDroppedFrames(
                streamUrl = "http://cdn/movie.mkv",
                droppedFrames = 20,
                isLive = false,
                isPlaying = true,
                isBuffering = false,
                isSeeking = false,
                isMpvEngine = false,
                nowElapsedMs = 4_000L,
            ),
        )

        // Reset via seek clears window and re-arms grace
        tracker.onPlaybackStartedOrSeeked(nowElapsedMs = 5_000L)
        assertFalse(
            tracker.recordDroppedFrames(
                streamUrl = "http://cdn/movie.mkv",
                droppedFrames = 10,
                isLive = false,
                isPlaying = true,
                isBuffering = false,
                isSeeking = false,
                isMpvEngine = false,
                nowElapsedMs = 7_500L,
            ),
        )

        // Small normal blips stay below threshold
        assertFalse(tracker.recordDroppedFrames("http://cdn/movie.mkv", 2, false, true, false, false, false, 9_000L))
        assertFalse(tracker.recordDroppedFrames("http://cdn/movie.mkv", 2, false, true, false, false, false, 10_000L))
    }

    @Test
    fun triggersOnceOnSustainedSevereDropsAndResetsForNewStream() {
        val tracker = DroppedFrameWatchdogTracker()
        tracker.reset(streamUrl = "http://cdn/a.mkv", nowElapsedMs = 0L)

        assertFalse(tracker.recordDroppedFrames("http://cdn/a.mkv", 10, false, true, false, false, false, 4_000L))
        assertTrue(tracker.recordDroppedFrames("http://cdn/a.mkv", 9, false, true, false, false, false, 5_500L))

        // One-shot per stream URL
        assertFalse(tracker.recordDroppedFrames("http://cdn/a.mkv", 20, false, true, false, false, false, 6_000L))
        assertFalse(tracker.recordDroppedFrames("http://cdn/a.mkv", 20, false, true, false, false, false, 7_000L))

        // New stream URL resets trigger state
        tracker.reset(streamUrl = "http://cdn/b.mkv", nowElapsedMs = 10_000L)
        assertFalse(tracker.recordDroppedFrames("http://cdn/b.mkv", 12, false, true, false, false, false, 14_000L))
        assertTrue(tracker.recordDroppedFrames("http://cdn/b.mkv", 8, false, true, false, false, false, 16_000L))
    }

    @Test
    fun ignoresLivePausedBufferingSeekingAndMpvEngine() {
        val tracker = DroppedFrameWatchdogTracker()
        tracker.reset(streamUrl = "http://cdn/c.mkv", nowElapsedMs = 0L)
        assertFalse(tracker.recordDroppedFrames("http://cdn/c.mkv", 30, isLive = true, true, false, false, false, 5_000L))
        assertFalse(tracker.recordDroppedFrames("http://cdn/c.mkv", 30, false, isPlaying = false, false, false, false, 5_000L))
        assertFalse(tracker.recordDroppedFrames("http://cdn/c.mkv", 30, false, true, isBuffering = true, false, false, 5_000L))
        assertFalse(tracker.recordDroppedFrames("http://cdn/c.mkv", 30, false, true, false, isSeeking = true, false, 5_000L))
        assertFalse(tracker.recordDroppedFrames("http://cdn/c.mkv", 30, false, true, false, false, isMpvEngine = true, 5_000L))
    }
}
