package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamQuickFilterTest {

    private fun videoStream(
        name: String,
        title: String,
        quality: String? = null,
        qualityValue: Int = 0,
    ) = Stream(
        name = name,
        title = title,
        description = null,
        url = "https://example.com/${title.hashCode()}.mkv",
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Addon",
        addonLogo = null,
        quality = quality,
        qualityValue = qualityValue,
    )

    private fun infoCard(title: String) = Stream(
        name = "Info",
        title = title,
        description = "Non-video status card",
        url = null,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Addon",
        addonLogo = null,
    )

    @Test
    fun matchesExplicitResolutionAndBitrateBoundaryAndHidesNonVideoCards() {
        val s4kHeavy = videoStream("Addon 4K", "Movie 2160p Remux 35.0 Mbps", qualityValue = 2160)
        val s4kLight = videoStream("Addon 4K", "Movie 2160p WEB-DL 20.0 Mbps", qualityValue = 2160)
        val s1080Over = videoStream("Addon 1080p", "Movie 1080p BluRay 20.1 Mbps", qualityValue = 1080)
        val sUnknown = videoStream("Addon", "Movie Raw Stream")
        val card = infoCard("Limit reached")

        assertTrue(StreamQuickFilterPolicy.matches(s4kHeavy, StreamQuickFilter.UHD_4K))
        assertTrue(StreamQuickFilterPolicy.matches(s4kLight, StreamQuickFilter.UHD_4K))
        assertFalse(StreamQuickFilterPolicy.matches(s1080Over, StreamQuickFilter.UHD_4K))

        assertTrue(StreamQuickFilterPolicy.matches(s1080Over, StreamQuickFilter.FHD_1080P))
        assertFalse(StreamQuickFilterPolicy.matches(sUnknown, StreamQuickFilter.FHD_1080P))

        assertTrue(StreamQuickFilterPolicy.matches(s4kLight, StreamQuickFilter.LIGHT_20MBPS))
        assertFalse(StreamQuickFilterPolicy.matches(s1080Over, StreamQuickFilter.LIGHT_20MBPS))
        assertFalse(StreamQuickFilterPolicy.matches(sUnknown, StreamQuickFilter.LIGHT_20MBPS))

        val filtered = StreamQuickFilterPolicy.filterStreams(
            listOf(s4kHeavy, s4kLight, s1080Over, sUnknown, card),
            StreamQuickFilter.LIGHT_20MBPS,
        )
        assertEquals(listOf(s4kLight), filtered)
    }

    @Test
    fun computeVisibleOptionsHidesBarForSmallOrUniformListsAndOmitsZeroMatchChips() {
        val single = listOf(videoStream("A", "Movie 1080p 8 Mbps", qualityValue = 1080))
        assertTrue(StreamQuickFilterPolicy.computeVisibleOptions(single).isEmpty())

        val uniform = listOf(
            videoStream("A", "One 1080p 8 Mbps", qualityValue = 1080),
            videoStream("A", "Two 1080p 10 Mbps", qualityValue = 1080),
        )
        assertTrue(StreamQuickFilterPolicy.computeVisibleOptions(uniform).isEmpty())

        val mixed = listOf(
            videoStream("A", "One 2160p 40 Mbps", qualityValue = 2160),
            videoStream("A", "Two 1080p 12 Mbps", qualityValue = 1080),
            infoCard("Status"),
        )
        val options = StreamQuickFilterPolicy.computeVisibleOptions(mixed)
        assertEquals(
            listOf(
                StreamQuickFilterOption(StreamQuickFilter.ALL, 2),
                StreamQuickFilterOption(StreamQuickFilter.UHD_4K, 1),
                StreamQuickFilterOption(StreamQuickFilter.FHD_1080P, 1),
                StreamQuickFilterOption(StreamQuickFilter.LIGHT_20MBPS, 1),
            ),
            options,
        )

        val no4kOptions = listOf(
            StreamQuickFilterOption(StreamQuickFilter.ALL, 2),
            StreamQuickFilterOption(StreamQuickFilter.FHD_1080P, 1),
        )
        assertEquals(
            StreamQuickFilter.ALL,
            StreamQuickFilterPolicy.resolveEffectiveFilter(StreamQuickFilter.UHD_4K, no4kOptions),
        )
        assertEquals(
            StreamQuickFilter.FHD_1080P,
            StreamQuickFilterPolicy.resolveEffectiveFilter(StreamQuickFilter.FHD_1080P, no4kOptions),
        )
    }
}
