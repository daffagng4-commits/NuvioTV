package com.nuvio.tv.core.network

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastComSpeedTesterTest {

    @After
    fun tearDown() {
        SpeedTestCache.clear()
    }

    @Test
    fun parsesFastComScriptPathTokenAndTargetUrls() {
        val html = """<html><head><script src="/app-a1b2c3.js"></script></head></html>"""
        assertEquals("/app-a1b2c3.js", FastComSpeedTester.extractScriptPath(html))
        assertNull(FastComSpeedTester.extractScriptPath("<html></html>"))

        val js = """var cfg={token:"YXNkZmFzZGxmbnNkYWZoYXNkZmhrYWxm",urlCount:5};"""
        assertEquals("YXNkZmFzZGxmbnNkYWZoYXNkZmhrYWxm", FastComSpeedTester.extractApiToken(js))
        assertNull(FastComSpeedTester.extractApiToken("var cfg={};"))

        val json = """
            {
              "targets": [
                {"url": "https://cdn1.nflxvideo.net/speed/1"},
                {"url": "https://cdn2.nflxvideo.net/speed/2"},
                {"url": "   "}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf("https://cdn1.nflxvideo.net/speed/1", "https://cdn2.nflxvideo.net/speed/2"),
            FastComSpeedTester.extractTargetUrls(json),
        )
        assertTrue(FastComSpeedTester.extractTargetUrls("{bad").isEmpty())
    }

    @Test
    fun sharedCacheHitsWithin20MinutesAndExpiresOrInvalidatesByNetwork() {
        SpeedTestCache.put(
            networkSignature = "wifi:101",
            downloadMbps = 92.4,
            latencyMs = 18L,
            source = SpeedTestSource.FAST_COM,
            nowMs = 1_000L,
        )

        val hit = SpeedTestCache.getFresh("wifi:101", nowMs = 1_000L + 19 * 60_000L)
        assertNotNull(hit)
        assertEquals(92.4, hit!!.downloadMbps, 0.01)
        assertEquals(18L, hit.latencyMs)

        // Different network signature misses cache
        assertNull(SpeedTestCache.getFresh("eth:202", nowMs = 1_000L + 60_000L))

        // At exact 20-minute boundary cache expires
        assertNull(SpeedTestCache.getFresh("wifi:101", nowMs = 1_000L + SpeedTestCache.CACHE_TTL_MS))
    }

    @Test
    fun forceRefreshBypassesCacheAndFallsBackToCloudflareWhenFastComFails() = runTest {
        SpeedTestCache.put(
            networkSignature = "wifi:1",
            downloadMbps = 92.4,
            source = SpeedTestSource.FAST_COM,
            nowMs = 1_000L,
        )

        var fastCalls = 0
        val cached = FastComSpeedTester.measureDownloadWithFallback(
            networkSignature = "wifi:1",
            forceRefresh = false,
            nowMs = 2_000L,
            fastComRunner = { fastCalls++; 55.0 },
            fallbackRunner = { 10.0 to SpeedTestSource.CLOUDFLARE_FALLBACK },
        )
        assertEquals(0, fastCalls)
        assertEquals(92.4, cached!!.downloadMbps, 0.01)

        val fallback = FastComSpeedTester.measureDownloadWithFallback(
            networkSignature = "wifi:1",
            forceRefresh = true,
            nowMs = 3_000L,
            fastComRunner = { fastCalls++; throw RuntimeException("blocked") },
            fallbackRunner = { 64.5 to SpeedTestSource.CLOUDFLARE_FALLBACK },
        )
        assertEquals(1, fastCalls)
        assertEquals(64.5, fallback!!.downloadMbps, 0.01)
        assertEquals(SpeedTestSource.CLOUDFLARE_FALLBACK, fallback.source)
    }
}
