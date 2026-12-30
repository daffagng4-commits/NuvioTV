package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyModeStreamRankerTest {

    private val tv4k = DeviceCapabilityProfile(
        maxDisplayHeight = 2160,
        maxHwVideoHeight = 2160,
        supportsHdr10 = true,
        supportsDolbyVision = true,
        hasHwAv1 = true,
        hasHwHevc10Bit = true,
    )

    private val tv1080p = DeviceCapabilityProfile(
        maxDisplayHeight = 1080,
        maxHwVideoHeight = 1080,
        supportsHdr10 = true,
        supportsDolbyVision = false,
        hasHwAv1 = false,
        hasHwHevc10Bit = true,
        dvConversionEnabled = false,
    )

    private fun httpStream(
        name: String,
        url: String,
        addonName: String = "RandomAddonXYZ",
        description: String? = null,
        videoSize: Long? = null,
        cacheState: StreamDebridCacheState? = StreamDebridCacheState.CACHED,
    ) = Stream(
        name = name,
        title = name,
        description = description,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = videoSize?.let {
            StreamBehaviorHints(
                notWebReady = false,
                bingeGroup = null,
                countryWhitelist = null,
                proxyHeaders = null,
                videoSize = it,
                filename = null,
            )
        },
        addonName = addonName,
        addonLogo = null,
        debridCacheStatus = cacheState?.let {
            StreamDebridCacheStatus(
                providerId = "rd",
                providerName = "TestDebrid",
                state = it,
            )
        },
    )

    private fun torrentStream(
        name: String,
        infoHash: String,
        addonName: String = "CustomScraper99",
    ) = Stream(
        name = name,
        title = name,
        description = null,
        url = null,
        ytId = null,
        infoHash = infoHash,
        fileIdx = 0,
        externalUrl = null,
        behaviorHints = null,
        addonName = addonName,
        addonLogo = null,
        debridCacheStatus = StreamDebridCacheStatus(
            providerId = "rd",
            providerName = "TestDebrid",
            state = StreamDebridCacheState.CACHED,
        ),
    )

    @Test
    fun ordersFourClassesCorrectlyIgnoringAddonNames() {
        val classA4k = httpStream("4K WEB-DL 18 Mbps", "https://cdn.example/a4k.mkv", addonName = "BrandNewAddonA")
        val classA1080 = httpStream("1080p BluRay 12 Mbps", "https://cdn.example/a1080.mkv", addonName = "RandomAddonXYZ")
        val classA720 = httpStream("720p WEB-DL 5 Mbps", "https://cdn.example/a720.mkv", addonName = "ZetaAddon")
        val classBUnknown = httpStream("1080p Direct", "https://cdn.example/direct.mkv", addonName = "UnknownDriveAddon")
        val classBHls = httpStream("720p Live", "https://cdn.example/master.m3u8", addonName = "StreamHlsAddon")
        val classCHigh = httpStream("4K REMUX 65 Mbps", "https://cdn.example/c65.mkv", addonName = "RemuxAddon")
        val classCLower = httpStream("4K REMUX 28 Mbps", "https://cdn.example/c28.mkv", addonName = "RemuxAddon2")
        val classDP2p = torrentStream("1080p BluRay", "0123456789abcdef0123456789abcdef01234567")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(
                classDP2p,
                classCHigh,
                classBHls,
                classA720,
                classCLower,
                classBUnknown,
                classA1080,
                classA4k,
            ),
            device = tv4k,
            fallbackRuntimeMinutes = 120,
            blacklist = SessionBadStreamBlacklistStore(),
        )

        assertEquals(
            listOf(
                "4K WEB-DL 18 Mbps",
                "1080p BluRay 12 Mbps",
                "720p WEB-DL 5 Mbps",
                "1080p Direct",
                "720p Live",
                "4K REMUX 28 Mbps",
                "4K REMUX 65 Mbps",
                "1080p BluRay",
            ),
            ranked.map { it.stream.name },
        )
        assertEquals(EasyModeClass.CLASS_A_SAFE_HTTP, ranked[0].streamClass)
        assertEquals(EasyModeClass.CLASS_B_UNKNOWN_HTTP, ranked[3].streamClass)
        assertEquals(EasyModeClass.CLASS_C_HIGH_BITRATE_FALLBACK, ranked[5].streamClass)
        assertEquals(EasyModeClass.CLASS_D_P2P_TORRENT, ranked[7].streamClass)
    }

    @Test
    fun tv1080pPrefers1080pUnder20MbpsOver4k() {
        val s4k = httpStream("4K WEB-DL 18 Mbps", "https://cdn.example/4k.mkv")
        val s1080 = httpStream("1080p BluRay 14 Mbps", "https://cdn.example/1080.mkv")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(s4k, s1080),
            device = tv1080p,
            blacklist = SessionBadStreamBlacklistStore(),
        )

        assertEquals("1080p BluRay 14 Mbps", ranked.first().stream.name)
    }

    @Test
    fun rejectsInfoCardsExternalCamUncachedUnsupportedCodecsAndBlacklisted() {
        val blacklist = SessionBadStreamBlacklistStore()
        val infoCard = Stream(
            name = "Info Card",
            title = "Status info only",
            description = "Not playable",
            url = null,
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "RandomInfoAddon",
            addonLogo = null,
        )
        val externalOnly = httpStream("External Page", "https://example.com").copy(
            url = null,
            externalUrl = "https://example.com/watch",
        )
        val cam = httpStream("1080p HDCAM 5 Mbps", "https://cdn.example/cam.mkv")
        val uncachedEmoji = httpStream("1080p ⏳ 10 Mbps", "https://cdn.example/uncached1.mkv", cacheState = null)
        val uncachedState = httpStream("1080p 10 Mbps", "https://cdn.example/uncached2.mkv", cacheState = StreamDebridCacheState.NOT_CACHED)
        val uncachedDownload = httpStream("1080p Download 10 Mbps", "https://cdn.example/uncached3.mkv", cacheState = null)
        val av1NoHw = httpStream("1080p AV1 8 Mbps", "https://cdn.example/av1.mkv")
        val pureDv = httpStream("4K DV 15 Mbps", "https://cdn.example/dv.mkv")
        val blacklistedStream = httpStream("1080p WEB-DL 15 Mbps", "https://cdn.example/bad.mkv")
        blacklist.markBad(blacklistedStream, "http_404")

        val valid = httpStream("1080p WEB-DL 10 Mbps", "https://cdn.example/good.mkv")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(
                infoCard,
                externalOnly,
                cam,
                uncachedEmoji,
                uncachedState,
                uncachedDownload,
                av1NoHw,
                pureDv,
                blacklistedStream,
                valid,
            ),
            device = tv1080p,
            blacklist = blacklist,
        )

        assertEquals(listOf("1080p WEB-DL 10 Mbps"), ranked.map { it.stream.name })
    }

    @Test
    fun blacklistExpiresAfterTtl() {
        var nowMs = 1_000L
        val store = SessionBadStreamBlacklistStore(ttlMs = 10_000L, clock = { nowMs })
        val stream = httpStream("1080p 10 Mbps", "https://cdn.example/movie.mkv#frag")

        store.markBad(stream, "timeout")
        assertTrue(store.isBlacklisted(stream))
        assertTrue(store.isBlacklistedUrl("HTTPS://CDN.EXAMPLE/movie.mkv"))

        nowMs += 10_001L
        assertFalse(store.isBlacklisted(stream))
    }
}
