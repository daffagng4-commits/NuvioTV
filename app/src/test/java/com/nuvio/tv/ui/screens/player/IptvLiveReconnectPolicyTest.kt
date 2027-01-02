package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.iptv.XtreamLiveChannel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvLiveReconnectPolicyTest {

    @After
    fun tearDown() {
        IptvLiveSessionHolder.clear()
    }

    @Test
    fun retriesThreeTimesWithExpectedBackoffAndTsFallbackOnFinalAttempt() {
        val hlsUrl = "http://iptv.example.com:8080/live/user/pass/101.m3u8"

        val d1 = IptvLiveReconnectPolicy.evaluate(true, 0, hlsUrl, isUserPaused = false, isInBackground = false)
        assertTrue(d1.shouldRetry)
        assertEquals(1, d1.attemptNumber)
        assertEquals(1_500L, d1.delayMs)
        assertFalse(d1.switchToMpegTsFallback)
        assertEquals(hlsUrl, IptvLiveReconnectPolicy.buildNextUrl(hlsUrl, d1))

        val d2 = IptvLiveReconnectPolicy.evaluate(true, 1, hlsUrl, isUserPaused = false, isInBackground = false)
        assertTrue(d2.shouldRetry)
        assertEquals(2, d2.attemptNumber)
        assertEquals(3_000L, d2.delayMs)
        assertFalse(d2.switchToMpegTsFallback)

        val d3 = IptvLiveReconnectPolicy.evaluate(true, 2, hlsUrl, isUserPaused = false, isInBackground = false)
        assertTrue(d3.shouldRetry)
        assertEquals(3, d3.attemptNumber)
        assertEquals(5_000L, d3.delayMs)
        assertTrue(d3.switchToMpegTsFallback)
        assertEquals(
            "http://iptv.example.com:8080/live/user/pass/101.ts",
            IptvLiveReconnectPolicy.buildNextUrl(hlsUrl, d3),
        )

        val d4 = IptvLiveReconnectPolicy.evaluate(true, 3, hlsUrl, isUserPaused = false, isInBackground = false)
        assertFalse(d4.shouldRetry)
    }

    @Test
    fun doesNotSwapToTsWhenAlreadyTsOrDisabledWhenPausedOrBackground() {
        val tsUrl = "http://iptv.example.com:8080/live/user/pass/101.ts"
        val finalAttempt = IptvLiveReconnectPolicy.evaluate(true, 2, tsUrl, isUserPaused = false, isInBackground = false)
        assertTrue(finalAttempt.shouldRetry)
        assertFalse(finalAttempt.switchToMpegTsFallback)

        assertFalse(IptvLiveReconnectPolicy.evaluate(false, 0, tsUrl, isUserPaused = false, isInBackground = false).shouldRetry)
        assertFalse(IptvLiveReconnectPolicy.evaluate(true, 0, tsUrl, isUserPaused = true, isInBackground = false).shouldRetry)
        assertFalse(IptvLiveReconnectPolicy.evaluate(true, 0, tsUrl, isUserPaused = false, isInBackground = true).shouldRetry)
    }

    @Test
    fun sessionHolderWrapsAroundAndClearsCleanly() {
        val channels = listOf(
            XtreamLiveChannel(1, "CH 1", "10"),
            XtreamLiveChannel(2, "CH 2", "10"),
            XtreamLiveChannel(3, "CH 3", "10"),
        )
        IptvLiveSessionHolder.startSession(channels, 0)
        assertTrue(IptvLiveSessionHolder.isActive())
        assertTrue(IptvLiveSessionHolder.canZap())
        assertEquals(3, IptvLiveSessionHolder.step(-1)?.streamId)
        assertEquals(1, IptvLiveSessionHolder.step(1)?.streamId)
        assertEquals(2, IptvLiveSessionHolder.step(1)?.streamId)

        IptvLiveSessionHolder.clear()
        assertFalse(IptvLiveSessionHolder.isActive())
        assertNull(IptvLiveSessionHolder.step(1))
    }
}
