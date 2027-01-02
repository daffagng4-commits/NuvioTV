package com.nuvio.tv.ui.screens.player

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IptvLiveStartupPolicyTest {

    @Test
    fun enablesAllFastStartFlagsForIptvLiveOrChannelContentType() {
        val bySession = IptvLiveStartupPolicy.resolve(isIptvLiveSession = true, contentType = null)
        assertTrue(bySession.isFastStartLive)
        assertTrue(bySession.bypassMimeProbe)
        assertTrue(bySession.bypassClipPlaylistProbe)
        assertTrue(bySession.bypassAfrPreflight)
        assertTrue(bySession.bypassLibass)
        assertTrue(bySession.forceSingleConnectionNoVodCache)
        assertTrue(bySession.useLowLatencyLoadControl)

        val byType = IptvLiveStartupPolicy.resolve(isIptvLiveSession = false, contentType = "channel")
        assertTrue(byType.isFastStartLive)
        assertTrue(byType.bypassMimeProbe)
        assertTrue(byType.forceSingleConnectionNoVodCache)
        assertTrue(byType.useLowLatencyLoadControl)

        assertEquals(4_000, IptvLiveStartupPolicy.LIVE_MIN_BUFFER_MS)
        assertEquals(12_000, IptvLiveStartupPolicy.LIVE_MAX_BUFFER_MS)
        assertEquals(1_000, IptvLiveStartupPolicy.LIVE_BUFFER_FOR_PLAYBACK_MS)
        assertEquals(2_000, IptvLiveStartupPolicy.LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertEquals(0, IptvLiveStartupPolicy.LIVE_BACK_BUFFER_MS)
    }

    @Test
    fun leavesVodMoviesAndSeriesUntouched() {
        val movie = IptvLiveStartupPolicy.resolve(isIptvLiveSession = false, contentType = "movie")
        assertFalse(movie.isFastStartLive)
        assertFalse(movie.bypassMimeProbe)
        assertFalse(movie.bypassClipPlaylistProbe)
        assertFalse(movie.bypassAfrPreflight)
        assertFalse(movie.bypassLibass)
        assertFalse(movie.forceSingleConnectionNoVodCache)
        assertFalse(movie.useLowLatencyLoadControl)

        val series = IptvLiveStartupPolicy.resolve(isIptvLiveSession = false, contentType = "tv")
        assertFalse(series.isFastStartLive)
    }

    @Test
    fun zeroProbeMimeTypeMapsTsAndM3u8WithoutNetwork() {
        assertEquals(
            MimeTypes.VIDEO_MP2T,
            IptvLiveStartupPolicy.resolveZeroProbeMimeType("http://iptv.example/live/u/p/123.ts"),
        )
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            IptvLiveStartupPolicy.resolveZeroProbeMimeType("http://iptv.example/live/u/p/123.m3u8?token=abc"),
        )
        assertEquals(
            MimeTypes.VIDEO_MP4,
            IptvLiveStartupPolicy.resolveZeroProbeMimeType("http://iptv.example/live/u/p/123.ts", MimeTypes.VIDEO_MP4),
        )
        assertNull(IptvLiveStartupPolicy.resolveZeroProbeMimeType("http://iptv.example/live/u/p/123"))
    }
}
