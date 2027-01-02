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

    @Test
    fun canReuseCachedLinkChecksActiveAddonsServersAndBlacklist() {
        val active = listOf("AddonAlpha", "NewScraperX")
        val servers = listOf("HomeJellyfin")

        // Active addon (case-insensitive & trimmed) and not blacklisted -> allowed
        assertTrue(
            EasyModeStreamRanker.canReuseCachedLinkForEasyMode(
                cachedAddonName = "  newscraperx  ",
                activeAddonNames = active,
                serverSourceNames = servers,
                isBlacklisted = false,
            ),
        )
        // Native server source -> allowed
        assertTrue(
            EasyModeStreamRanker.canReuseCachedLinkForEasyMode(
                cachedAddonName = "homejellyfin",
                activeAddonNames = active,
                serverSourceNames = servers,
                isBlacklisted = false,
            ),
        )
        // Null/blank addonName and not blacklisted -> allowed
        assertTrue(
            EasyModeStreamRanker.canReuseCachedLinkForEasyMode(
                cachedAddonName = "   ",
                activeAddonNames = active,
                serverSourceNames = servers,
                isBlacklisted = false,
            ),
        )
        // Uninstalled / disabled addon -> rejected
        assertFalse(
            EasyModeStreamRanker.canReuseCachedLinkForEasyMode(
                cachedAddonName = "RemovedAddon",
                activeAddonNames = active,
                serverSourceNames = servers,
                isBlacklisted = false,
            ),
        )
        // Blacklisted even when addon is active or null -> rejected
        assertFalse(
            EasyModeStreamRanker.canReuseCachedLinkForEasyMode(
                cachedAddonName = "AddonAlpha",
                activeAddonNames = active,
                serverSourceNames = servers,
                isBlacklisted = true,
            ),
        )
        assertFalse(
            EasyModeStreamRanker.canReuseCachedLinkForEasyMode(
                cachedAddonName = null,
                activeAddonNames = active,
                serverSourceNames = servers,
                isBlacklisted = true,
            ),
        )
    }

    @Test
    fun hasIdealEarlyPickCandidateRespectsDisplayResolutionAndClassA() {
        val tv720p = tv1080p.copy(maxDisplayHeight = 720, maxHwVideoHeight = 720)
        val cA720 = EasyModeStreamRanker.rank(
            listOf(httpStream("720p WEB-DL 5 Mbps", "https://cdn.example/720.mkv")),
            device = tv4k,
            blacklist = SessionBadStreamBlacklistStore(),
        )
        val cA480 = EasyModeStreamRanker.rank(
            listOf(httpStream("480p WEB-DL 2 Mbps", "https://cdn.example/480.mkv")),
            device = tv4k,
            blacklist = SessionBadStreamBlacklistStore(),
        )
        val cB1080 = EasyModeStreamRanker.rank(
            listOf(httpStream("1080p Direct", "https://cdn.example/direct.mkv")),
            device = tv4k,
            blacklist = SessionBadStreamBlacklistStore(),
        )
        val cA1080 = EasyModeStreamRanker.rank(
            listOf(httpStream("1080p WEB-DL 10 Mbps", "https://cdn.example/1080.mkv")),
            device = tv4k,
            blacklist = SessionBadStreamBlacklistStore(),
        )
        val cA4k = EasyModeStreamRanker.rank(
            listOf(httpStream("4K WEB-DL 18 Mbps", "https://cdn.example/4k.mkv")),
            device = tv4k,
            blacklist = SessionBadStreamBlacklistStore(),
        )

        // TV 1080p / 4K requires >= 1080p Class A for Early-Pick
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA720, tv1080p))
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA720, tv4k))
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA480, tv1080p))
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cB1080, tv4k))
        assertTrue(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA1080, tv1080p))
        assertTrue(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA1080, tv4k))
        assertTrue(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA4k, tv4k))

        // TV 720p accepts 720p Class A, rejects 480p
        assertTrue(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA720, tv720p))
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(cA480, tv720p))
    }

    @Test
    fun rankedStreamsHolderNormalizesKeysAndInvalidatesOnAddonChange() {
        EasyModeRankedStreamsHolder.clear()
        try {
            val k1 = EasyModeRankedStreamsHolder.buildKey(" Movie ", " TT123456 ", null, null)
            val k2 = EasyModeRankedStreamsHolder.buildKey("movie", "tt123456", null, null)
            assertEquals(k1, k2)

            val sample = listOf(httpStream("1080p WEB-DL 10 Mbps", "https://cdn.example/m.mkv", addonName = "NewScraperX"))
            assertFalse(EasyModeRankedStreamsHolder.invalidateIfAddonsChanged(setOf("AddonA", "NewScraperX")))
            EasyModeRankedStreamsHolder.set(k1, sample)
            assertEquals(1, EasyModeRankedStreamsHolder.get(k2).size)

            // Same set ignoring case/whitespace/order -> preserved
            assertFalse(EasyModeRankedStreamsHolder.invalidateIfAddonsChanged(setOf(" newscraperx ", "ADDONA")))
            assertEquals(1, EasyModeRankedStreamsHolder.get(k2).size)

            // Addon installed -> cleared
            assertTrue(EasyModeRankedStreamsHolder.invalidateIfAddonsChanged(setOf("AddonA", "NewScraperX", "AddonB")))
            assertTrue(EasyModeRankedStreamsHolder.get(k2).isEmpty())

            // Re-populate and uninstall addon -> cleared
            EasyModeRankedStreamsHolder.set(k1, sample)
            assertEquals(1, EasyModeRankedStreamsHolder.get(k2).size)
            assertTrue(EasyModeRankedStreamsHolder.invalidateIfAddonsChanged(setOf("AddonA")))
            assertTrue(EasyModeRankedStreamsHolder.get(k2).isEmpty())
        } finally {
            EasyModeRankedStreamsHolder.clear()
        }
    }

    @Test
    fun ranksArbitraryNewAddonNameWithoutHardcoding() {
        val safeA = httpStream("1080p WEB-DL 12 Mbps", "https://cdn.example/new-a.mkv", addonName = "NewScraperX")
        val unknownB = httpStream("1080p Direct", "https://cdn.example/new-b.mkv", addonName = "NewScraperX")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(unknownB, safeA),
            device = tv4k,
            blacklist = SessionBadStreamBlacklistStore(),
        )

        assertEquals(2, ranked.size)
        assertEquals(EasyModeClass.CLASS_A_SAFE_HTTP, ranked[0].streamClass)
        assertEquals("1080p WEB-DL 12 Mbps", ranked[0].stream.name)
        assertEquals(EasyModeClass.CLASS_B_UNKNOWN_HTTP, ranked[1].streamClass)
        assertEquals("1080p Direct", ranked[1].stream.name)
    }

    @Test
    fun safetyNetFallbackKeepsPlayableStreamsWhenHwFilterRejectsAll() {
        val strictDevice = tv1080p.copy(hasHwHevc10Bit = false, maxHwBitrateMbps = 5.0)
        val s35 = httpStream("4K HEVC 10bit 35 Mbps", "https://cdn.example/s35.mkv")
        val s18 = httpStream("1080p HEVC 10bit 18 Mbps", "https://cdn.example/s18.mkv")
        val s12 = httpStream("1080p HEVC 10bit 12 Mbps", "https://cdn.example/s12.mkv")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(s35, s18, s12),
            device = strictDevice,
            blacklist = SessionBadStreamBlacklistStore(),
        )

        assertEquals(
            listOf("1080p HEVC 10bit 12 Mbps", "1080p HEVC 10bit 18 Mbps", "4K HEVC 10bit 35 Mbps"),
            ranked.map { it.stream.name },
        )
        assertTrue(ranked.all { it.isSafetyNetFallback })
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(ranked, strictDevice))
    }

    @Test
    fun safetyNetFallbackStillRespectsBlacklistAndNonVideoCards() {
        val strictDevice = tv1080p.copy(hasHwHevc10Bit = false, maxHwBitrateMbps = 5.0)
        val infoCard = Stream(
            name = "Status Film",
            title = "Info only",
            description = null,
            url = null,
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "Status Film",
            addonLogo = null,
        )
        val externalOnly = httpStream("External", "https://example.com").copy(
            url = null,
            externalUrl = "https://example.com/watch",
        )
        val blacklisted = httpStream("1080p HEVC 10bit 10 Mbps", "https://cdn.example/bad.mkv")
        val blacklist = SessionBadStreamBlacklistStore()
        blacklist.markBad(blacklisted, "short_placeholder_video")

        val emptyResult = EasyModeStreamRanker.rank(
            streams = listOf(infoCard, externalOnly, blacklisted),
            device = strictDevice,
            blacklist = blacklist,
        )
        assertTrue(emptyResult.isEmpty())

        val camFallback = httpStream("1080p HDCAM 6 Mbps", "https://cdn.example/cam.mkv")
        val validFallback = httpStream("1080p HEVC 10bit 15 Mbps", "https://cdn.example/ok.mkv")
        val nonEmptyResult = EasyModeStreamRanker.rank(
            streams = listOf(infoCard, externalOnly, blacklisted, camFallback, validFallback),
            device = strictDevice,
            blacklist = blacklist,
        )
        assertEquals(listOf("1080p HEVC 10bit 15 Mbps"), nonEmptyResult.map { it.stream.name })
        assertTrue(nonEmptyResult.first().isSafetyNetFallback)
    }

    @Test
    fun normalPriorityUnchangedWhenStandardCandidatesExist() {
        val av1NoHw = httpStream("1080p AV1 8 Mbps", "https://cdn.example/av1.mkv")
        val cam = httpStream("1080p HDCAM 6 Mbps", "https://cdn.example/cam.mkv")
        val safe1080 = httpStream("1080p WEB-DL 14 Mbps", "https://cdn.example/safe1080.mkv")
        val safe720 = httpStream("720p WEB-DL 5 Mbps", "https://cdn.example/safe720.mkv")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(av1NoHw, cam, safe720, safe1080),
            device = tv1080p,
            blacklist = SessionBadStreamBlacklistStore(),
        )

        assertEquals(listOf("1080p WEB-DL 14 Mbps", "720p WEB-DL 5 Mbps"), ranked.map { it.stream.name })
        assertTrue(ranked.none { it.isSafetyNetFallback })
    }

    @Test
    fun softDemotesSingleLanguageForeignDubWithoutDeletingAndKeepsMultiAudio() {
        val rusDub = httpStream("1080p WEB-DL RUS 12 Mbps", "https://cdn.example/rus.mkv")
        val eng = httpStream("1080p WEB-DL ENG 10 Mbps", "https://cdn.example/eng.mkv")
        val multi = httpStream("1080p WEB-DL MULTI 11 Mbps", "https://cdn.example/multi.mkv")
        val dual = httpStream("1080p WEB-DL Dual Audio HIN 13 Mbps", "https://cdn.example/dual.mkv")

        val ranked = EasyModeStreamRanker.rank(
            streams = listOf(rusDub, eng, multi, dual),
            device = tv1080p,
            blacklist = SessionBadStreamBlacklistStore(),
        )
        assertEquals(4, ranked.size)
        assertEquals("1080p WEB-DL RUS 12 Mbps", ranked.last().stream.name)
        assertTrue(ranked.last().isForeignDubOnly)
        assertTrue(ranked.dropLast(1).none { it.isForeignDubOnly })

        // Sole-source foreign dub stays playable and is not Early-Picked ahead of English.
        val onlyRus = EasyModeStreamRanker.rank(listOf(rusDub), device = tv1080p, blacklist = SessionBadStreamBlacklistStore())
        assertEquals(1, onlyRus.size)
        assertFalse(EasyModeStreamRanker.hasIdealEarlyPickCandidate(onlyRus, tv1080p))
    }
}
