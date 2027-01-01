package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortPlaceholderFailoverPolicyTest {

    @Test
    fun triggersOn8SecondErrorVideoForMoviesAndSeries() {
        assertTrue(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "movie",
                expectedRuntimeMinutes = null,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertTrue(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "movie",
                expectedRuntimeMinutes = 120,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertTrue(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "series",
                expectedRuntimeMinutes = 45,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertTrue(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 90_000L,
                contentType = "tv",
                expectedRuntimeMinutes = 45,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
    }

    @Test
    fun rejectsLiveShortFilmsTrailersAlreadyTriggeredAndNormalDurations() {
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "movie",
                expectedRuntimeMinutes = 120,
                isLive = true,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "movie",
                expectedRuntimeMinutes = 5,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "trailer",
                expectedRuntimeMinutes = null,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 8_000L,
                contentType = "movie",
                expectedRuntimeMinutes = 120,
                isLive = false,
                alreadyTriggeredForUrl = true,
            ),
        )
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 5_400_000L,
                contentType = "movie",
                expectedRuntimeMinutes = 90,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 90_001L,
                contentType = "movie",
                expectedRuntimeMinutes = 90,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
        assertFalse(
            ShortPlaceholderFailoverPolicy.shouldAutoFailoverShortClip(
                durationMs = 0L,
                contentType = "movie",
                expectedRuntimeMinutes = 90,
                isLive = false,
                alreadyTriggeredForUrl = false,
            ),
        )
    }
}
