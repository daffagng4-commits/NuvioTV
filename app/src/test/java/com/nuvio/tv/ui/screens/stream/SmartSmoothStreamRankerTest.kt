package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSmoothStreamRankerTest {

    private fun aioStream(
        name: String,
        description: String,
        url: String,
        addonName: String = "AIOStreams",
    ) = Stream(
        name = name,
        title = name,
        description = description,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = addonName,
        addonLogo = null,
    )

    @Test
    fun ranksGotS01E06On4kHdr10TvWith45MbpsAndDeletesZeroStreams() {
        val device = DeviceCapabilityProfile(
            maxDisplayHeight = 2160,
            supportsHdr10 = true,
            supportsDolbyVision = false,
            hasHwAv1 = true,
            hasHwHevc10Bit = true,
            maxHwVideoHeight = 2160,
            maxHwBitrateMbps = 120.0,
            isLowRamTier = false,
        )
        val streams = listOf(
            aioStream("1080p WEB-DL", "⚡ 4.49 GB / 294 GB | 11.3 Mbps | 52m:41s | H264", "https://cdn/11.mkv"),
            aioStream("2160p BluRay", "⚡ 9 GB / 190 GB | 22.8 Mbps | 52m:41s | HEVC HDR10", "https://cdn/22.mkv"),
            aioStream("2160p BluRay REMUX", "⚡ 31.8 GB / 653 GB | 80.4 Mbps | 52m:41s | HEVC HDR10", "https://cdn/80.mkv"),
            aioStream("2160p BluRay REMUX", "⚡ 31 GB / 636 GB | 78.4 Mbps | 52m:41s | HEVC HDR10", "https://cdn/78.mkv"),
        )

        val ranked = SmartSmoothStreamRanker.rankAddonStreams(
            streams = streams,
            device = device,
            measuredSpeedMbps = 45.0,
        )
        assertEquals("Must not delete any stream", 4, ranked.streams.size)
        assertEquals("https://cdn/22.mkv", ranked.streams[0].url)
        assertEquals("https://cdn/11.mkv", ranked.streams[1].url)
        assertEquals(SmoothTier.RECOMMENDED, ranked.assessments[SmartSmoothStreamRanker.assessmentKey(ranked.streams[0])]?.tier)
        assertEquals("✓ Rekomendasi", ranked.assessments[SmartSmoothStreamRanker.assessmentKey(ranked.streams[0])]?.badgeLabel)
        assertEquals(SmoothTier.RECOMMENDED, ranked.assessments[SmartSmoothStreamRanker.assessmentKey(ranked.streams[1])]?.tier)
        assertEquals(SmoothTier.NOT_RECOMMENDED, ranked.assessments[SmartSmoothStreamRanker.assessmentKey(ranked.streams[2])]?.tier)
        assertEquals(SmoothTier.NOT_RECOMMENDED, ranked.assessments[SmartSmoothStreamRanker.assessmentKey(ranked.streams[3])]?.tier)
    }

    @Test
    fun lowRamTvWithStrongHwAnd160MbpsAllows80MbpsRemuxAsGreenTopPick() {
        val lowRamDevice = DeviceCapabilityProfile(
            maxDisplayHeight = 2160,
            supportsHdr10 = true,
            supportsDolbyVision = true,
            hasHwAv1 = true,
            hasHwHevc10Bit = true,
            maxHwVideoHeight = 2160,
            maxHwBitrateMbps = 120.0,
            isLowRamTier = true,
        )
        val streams = listOf(
            aioStream("1080p WEB-DL", "⚡ 4.49 GB / 294 GB | 11.3 Mbps | 52m:41s | H264", "https://cdn/11.mkv"),
            aioStream("2160p BluRay REMUX", "⚡ 31.8 GB / 653 GB | 80.4 Mbps | 52m:41s | HEVC HDR10", "https://cdn/80.mkv"),
        )

        val ranked = SmartSmoothStreamRanker.rankAddonStreams(
            streams = streams,
            device = lowRamDevice,
            measuredSpeedMbps = 160.0,
        )
        assertEquals("https://cdn/80.mkv", ranked.streams[0].url)
        val remuxAssessment = ranked.assessments[SmartSmoothStreamRanker.assessmentKey(ranked.streams[0])]
        assertEquals(SmoothTier.RECOMMENDED, remuxAssessment?.tier)
    }

    @Test
    fun parsesEpisodeSizeBeforeSlashNotFullSeasonPack() {
        val stream = aioStream(
            name = "1080p WEB-DL",
            description = "⚡ 4.49 GB / 294 GB | 52m:41s | H264",
            url = "https://cdn/ep.mkv",
        )
        val sizeGb = SmartSmoothStreamRanker.extractEpisodeSizeGb(stream)
        assertNotNull(sizeGb)
        assertEquals(4.49, sizeGb!!, 0.01)

        val bitrate = SmartSmoothStreamRanker.extractBitrateMbps(stream)
        assertNotNull(bitrate)
        // (4.49 * 8192) / (52*60 + 41) ~= 11.6 Mbps
        assertTrue("Expected ~11.6 Mbps, got $bitrate", bitrate!! in 10.5..12.8)
    }

    @Test
    fun marksAv1RedWhenDeviceHasNoHwAv1Decoder() {
        val device = DeviceCapabilityProfile(
            maxDisplayHeight = 2160,
            supportsHdr10 = true,
            hasHwAv1 = false,
            hasHwHevc10Bit = true,
            maxHwVideoHeight = 2160,
        )
        val av1 = aioStream("1080p AV1", "⚡ 2.0 GB | 5.0 Mbps | AV1", "https://cdn/av1.mkv")
        val ranked = SmartSmoothStreamRanker.rankAddonStreams(listOf(av1), device, 100.0)
        val assessment = ranked.assessments[SmartSmoothStreamRanker.assessmentKey(av1)]
        assertEquals(SmoothTier.NOT_RECOMMENDED, assessment?.tier)
        assertEquals("No HW AV1", assessment?.reason)
    }

    @Test
    fun ignoresNonVideoInfoCardsUntouched() {
        val infoCard = Stream(
            name = "Status Film",
            title = "Available",
            description = "TMDB info only",
            url = null,
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "Status Film",
            addonLogo = null,
        )
        assertTrue(SmartSmoothStreamRanker.isNonVideoCard(infoCard))
        assertEquals(false, SmartSmoothStreamRanker.isVideoAddon(listOf(infoCard)))
        assertTrue(SmartSmoothStreamRanker.isVideoAddon(listOf(aioStream("1080p", "5 Mbps", "https://cdn/v.mkv"))))
        val ranked = SmartSmoothStreamRanker.rankAddonStreams(
            listOf(infoCard),
            DeviceCapabilityProfile(),
            measuredSpeedMbps = 50.0,
        )
        assertEquals(1, ranked.streams.size)
        assertTrue(ranked.assessments.isEmpty())
    }
}
