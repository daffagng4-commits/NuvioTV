package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSleepTimerPolicyTest {

    @Test
    fun availableModesHideEndOfEpisodeForLiveTv() {
        val liveModes = PlayerSleepTimerPolicy.availableModes(isLive = true)
        assertFalse(liveModes.contains(SleepTimerMode.END_OF_EPISODE))
        assertEquals(
            listOf(
                SleepTimerMode.OFF,
                SleepTimerMode.MIN_15,
                SleepTimerMode.MIN_30,
                SleepTimerMode.MIN_45,
                SleepTimerMode.MIN_60,
            ),
            liveModes,
        )

        val vodModes = PlayerSleepTimerPolicy.availableModes(isLive = false)
        assertTrue(vodModes.contains(SleepTimerMode.END_OF_EPISODE))
    }

    @Test
    fun armEndOfEpisodeOnLiveTvFallsBackToOff() {
        val snapshot = PlayerSleepTimerPolicy.arm(
            mode = SleepTimerMode.END_OF_EPISODE,
            nowElapsedMs = 1_000L,
            isLive = true,
        )
        assertEquals(SleepTimerMode.OFF, snapshot.mode)
        assertFalse(snapshot.isArmed)
        assertNull(snapshot.deadlineElapsedMs)
    }

    @Test
    fun timedCountdownWarnsAt30SecondsAndExpiresAtZero() {
        val start = 10_000L
        val armed = PlayerSleepTimerPolicy.arm(SleepTimerMode.MIN_15, start, isLive = false)
        assertTrue(armed.isArmed)
        assertEquals(15L * 60_000L, armed.remainingMs)
        assertFalse(armed.warningVisible)

        val at31s = PlayerSleepTimerPolicy.evaluateTick(armed, start + (15L * 60_000L) - 31_000L)
        assertFalse(at31s.warningVisible)
        assertFalse(at31s.expired)

        val at30s = PlayerSleepTimerPolicy.evaluateTick(armed, start + (15L * 60_000L) - 30_000L)
        assertTrue(at30s.warningVisible)
        assertFalse(at30s.expired)

        val at0s = PlayerSleepTimerPolicy.evaluateTick(armed, start + (15L * 60_000L))
        assertFalse(at0s.warningVisible)
        assertTrue(at0s.expired)
        assertEquals(0L, at0s.remainingMs)
    }

    @Test
    fun extendBy15MinWorksForTimedAndEndOfEpisode() {
        val start = 5_000L
        val armed = PlayerSleepTimerPolicy.arm(SleepTimerMode.MIN_15, start, isLive = false)
        val warned = PlayerSleepTimerPolicy.evaluateTick(armed, start + (15L * 60_000L) - 10_000L)
        assertTrue(warned.warningVisible)

        val extended = PlayerSleepTimerPolicy.extendBy15Min(warned, start + (15L * 60_000L) - 10_000L)
        assertFalse(extended.warningVisible)
        assertFalse(extended.expired)
        assertEquals(15L * 60_000L + 10_000L, extended.remainingMs)

        val eoe = PlayerSleepTimerPolicy.arm(SleepTimerMode.END_OF_EPISODE, start, isLive = false)
        val eoeExtended = PlayerSleepTimerPolicy.extendBy15Min(eoe, 20_000L)
        assertEquals(SleepTimerMode.MIN_15, eoeExtended.mode)
        assertEquals(15L * 60_000L, eoeExtended.remainingMs)
        assertFalse(eoeExtended.warningVisible)
    }

    @Test
    fun endOfEpisodeWarnsNearEndAndExpiresWhenPlaybackEnds() {
        val eoe = PlayerSleepTimerPolicy.arm(SleepTimerMode.END_OF_EPISODE, 0L, isLive = false)
        val midEpisode = PlayerSleepTimerPolicy.evaluateEndOfEpisode(eoe, remainingEpisodeMs = 120_000L, playbackEnded = false)
        assertFalse(midEpisode.warningVisible)
        assertFalse(midEpisode.expired)

        val nearEnd = PlayerSleepTimerPolicy.evaluateEndOfEpisode(eoe, remainingEpisodeMs = 20_000L, playbackEnded = false)
        assertTrue(nearEnd.warningVisible)
        assertFalse(nearEnd.expired)

        val ended = PlayerSleepTimerPolicy.evaluateEndOfEpisode(nearEnd, remainingEpisodeMs = 0L, playbackEnded = true)
        assertTrue(ended.expired)
        assertFalse(ended.warningVisible)
    }

    @Test
    fun formatRemainingCompactIsDeterministic() {
        assertEquals("0:28", PlayerSleepTimerPolicy.formatRemainingCompact(28_000L))
        assertEquals("14:30", PlayerSleepTimerPolicy.formatRemainingCompact(14L * 60_000L + 30_000L))
        assertEquals("1h00m", PlayerSleepTimerPolicy.formatRemainingCompact(60L * 60_000L))
        assertEquals("", PlayerSleepTimerPolicy.formatRemainingCompact(null))
    }
}
