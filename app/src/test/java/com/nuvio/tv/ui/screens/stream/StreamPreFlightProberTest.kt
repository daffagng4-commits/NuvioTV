package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamPreFlightProberTest {

    private lateinit var server: MockWebServer
    private val device = DeviceCapabilityProfile(
        maxDisplayHeight = 2160,
        maxHwVideoHeight = 2160,
        supportsHdr10 = true,
        supportsDolbyVision = true,
        hasHwAv1 = true,
        hasHwHevc10Bit = true,
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun streamAt(
        name: String,
        path: String,
        streamClass: EasyModeClass = EasyModeClass.CLASS_A_SAFE_HTTP,
        bitrateMbps: Double? = if (streamClass == EasyModeClass.CLASS_B_UNKNOWN_HTTP) null else 12.0,
    ): EasyModeRankedCandidate {
        val url = server.url(path).toString()
        val stream = Stream(
            name = name,
            title = name,
            description = null,
            url = url,
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "RandomAddonXYZ",
            addonLogo = null,
            debridCacheStatus = StreamDebridCacheStatus(
                providerId = "rd",
                providerName = "TestDebrid",
                state = StreamDebridCacheState.CACHED,
            ),
        )
        return EasyModeRankedCandidate(
            stream = stream,
            streamClass = streamClass,
            resolution = 1080,
            effectiveBitrateMbps = bitrateMbps,
            sourceQualityRank = 3,
            isHls = EasyModeStreamRanker.isHlsUrl(url),
            originalIndex = 0,
        )
    }

    @Test
    fun selectsFirstHealthy206VideoWithSingleRequest() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "video/x-matroska")
                .setHeader("Content-Range", "bytes 0-1023/4294967296")
                .setBody("x".repeat(1024)),
        )

        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(OkHttpClient(), blacklist = blacklist)
        val result = prober.selectFirstHealthy(
            candidates = listOf(
                streamAt("First", "/good.mkv"),
                streamAt("Second", "/backup.mkv"),
            ),
            device = device,
            fallbackRuntimeMinutes = 120,
        )

        assertTrue(result is PreFlightProbeResult.Selected)
        val selected = result as PreFlightProbeResult.Selected
        assertEquals("First", selected.candidate.stream.name)
        assertEquals(1, selected.probesExecuted)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun rejects404HtmlAndSmallPlaceholderThenBlacklistsAndSelectsNext() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/notfound.mkv" -> MockResponse().setResponseCode(404)
                "/quota.mkv" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<html><body>Quota exceeded</body></html>")
                "/placeholder.mkv" -> MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 0-1023/${2L * 1024L * 1024L}")
                    .setBody("x".repeat(1024))
                "/healthy.mkv" -> MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/x-matroska")
                    .setHeader("Content-Range", "bytes 0-1023/4294967296")
                    .setBody("x".repeat(1024))
                else -> MockResponse().setResponseCode(404)
            }
        }

        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(OkHttpClient(), blacklist = blacklist)
        val bad404 = streamAt("Bad404", "/notfound.mkv")
        val badHtml = streamAt("BadHtml", "/quota.mkv")
        val badSmall = streamAt("BadSmall", "/placeholder.mkv")
        val good = streamAt("Healthy", "/healthy.mkv")

        val result = prober.selectFirstHealthy(
            candidates = listOf(bad404, badHtml, badSmall, good),
            device = device,
            fallbackRuntimeMinutes = 120,
        )

        assertTrue(result is PreFlightProbeResult.Selected)
        val selected = result as PreFlightProbeResult.Selected
        assertEquals("Healthy", selected.candidate.stream.name)
        assertEquals(4, selected.probesExecuted)
        assertTrue(blacklist.isBlacklisted(bad404.stream))
        assertTrue(blacklist.isBlacklisted(badHtml.stream))
        assertTrue(blacklist.isBlacklisted(badSmall.stream))
        assertFalse(blacklist.isBlacklisted(good.stream))
    }

    @Test
    fun allowsSmallHlsManifestStartingWithExtm3u() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                .setHeader("Content-Length", "2048")
                .setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=5000000\nchunk.m3u8\n"),
        )

        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(OkHttpClient(), blacklist = blacklist)
        val hls = streamAt("HLS Stream", "/master.m3u8", streamClass = EasyModeClass.CLASS_B_UNKNOWN_HTTP)

        val result = prober.selectFirstHealthy(
            candidates = listOf(hls),
            device = device,
            fallbackRuntimeMinutes = 120,
        )

        assertTrue(result is PreFlightProbeResult.Selected)
        assertFalse(blacklist.isBlacklisted(hls.stream))
    }

    @Test
    fun classBHighBitrateDefersWithoutBlacklistingAndPrefersSaferAlternative() = runBlocking {
        // 36 GB over 120 minutes ~= 40 Mbps; 9 GB over 120 minutes ~= 10 Mbps
        val highBytes = 36L * 1_000_000_000L
        val safeBytes = 9L * 1_000_000_000L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/heavy.mkv" -> MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/x-matroska")
                    .setHeader("Content-Range", "bytes 0-1023/$highBytes")
                    .setBody("x".repeat(1024))
                "/safe.mkv" -> MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/x-matroska")
                    .setHeader("Content-Range", "bytes 0-1023/$safeBytes")
                    .setBody("x".repeat(1024))
                else -> MockResponse().setResponseCode(404)
            }
        }

        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(OkHttpClient(), blacklist = blacklist)
        val heavy = streamAt("HeavyUnknown", "/heavy.mkv", streamClass = EasyModeClass.CLASS_B_UNKNOWN_HTTP)
        val safe = streamAt("SafeUnknown", "/safe.mkv", streamClass = EasyModeClass.CLASS_B_UNKNOWN_HTTP)

        val pickedSafe = prober.selectFirstHealthy(
            candidates = listOf(heavy, safe),
            device = device,
            fallbackRuntimeMinutes = 120,
        ) as PreFlightProbeResult.Selected
        assertEquals("SafeUnknown", pickedSafe.candidate.stream.name)
        assertFalse("Over soft-cap must NOT be permanently blacklisted", blacklist.isBlacklisted(heavy.stream))

        val pickedFallback = prober.selectFirstHealthy(
            candidates = listOf(heavy),
            device = device,
            fallbackRuntimeMinutes = 120,
        ) as PreFlightProbeResult.Selected
        assertEquals("HeavyUnknown", pickedFallback.candidate.stream.name)
        assertTrue(pickedFallback.usedFallbackCandidate)
    }

    @Test
    fun enforcesMaxFourProbesLimit() = runBlocking {
        repeat(10) {
            server.enqueue(MockResponse().setResponseCode(500))
        }
        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(OkHttpClient(), blacklist = blacklist)
        val candidates = (1..10).map { idx -> streamAt("S$idx", "/fail-$idx.mkv") }

        val result = prober.selectFirstHealthy(
            candidates = candidates,
            device = device,
            fallbackRuntimeMinutes = 120,
        )

        assertTrue(result is PreFlightProbeResult.NoHealthyCandidate)
        assertEquals(4, (result as PreFlightProbeResult.NoHealthyCandidate).probesExecuted)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun softTimeoutDoesNotBlacklistAndReturnsFirstTimedOutCandidateAsFallback() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/x-matroska")
                    .setHeader("Content-Range", "bytes 0-1023/4294967296")
                    .setBody("x".repeat(1024))
                    .setHeadersDelay(1_200L, java.util.concurrent.TimeUnit.MILLISECONDS)
        }

        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(
            baseClient = OkHttpClient(),
            blacklist = blacklist,
            maxProbes = 2,
            probeTimeoutMs = 500L,
        )
        val first = streamAt("SlowFirst4K", "/slow1.mkv")
        val second = streamAt("SlowSecond", "/slow2.mkv")

        val result = prober.selectFirstHealthy(
            candidates = listOf(first, second),
            device = device,
            fallbackRuntimeMinutes = 120,
            contentType = "movie",
        )

        assertTrue("All soft timeouts must fall back to Selected, not NoHealthyCandidate", result is PreFlightProbeResult.Selected)
        val selected = result as PreFlightProbeResult.Selected
        assertEquals("SlowFirst4K", selected.candidate.stream.name)
        assertTrue(selected.usedFallbackCandidate)
        assertFalse("Soft timeout must NOT blacklist first", blacklist.isBlacklisted(first.stream))
        assertFalse("Soft timeout must NOT blacklist second", blacklist.isBlacklisted(second.stream))
    }

    @Test
    fun smallFileRejectedForMovieEvenWhenRuntimeIsNull() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "video/mp4")
                .setHeader("Content-Range", "bytes 0-1023/${500L * 1024L}")
                .setBody("x".repeat(1024)),
        )

        val blacklist = SessionBadStreamBlacklistStore()
        val prober = StreamPreFlightProber(OkHttpClient(), blacklist = blacklist)
        val placeholder = streamAt("ErrorVideo8s", "/error8s.mp4")

        val result = prober.selectFirstHealthy(
            candidates = listOf(placeholder),
            device = device,
            fallbackRuntimeMinutes = null,
            contentType = "movie",
        )

        assertTrue(result is PreFlightProbeResult.NoHealthyCandidate)
        assertTrue(blacklist.isBlacklisted(placeholder.stream))
    }
}
