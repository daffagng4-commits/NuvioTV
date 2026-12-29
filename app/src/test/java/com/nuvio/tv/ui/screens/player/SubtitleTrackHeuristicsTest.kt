package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleTrackHeuristicsTest {

    @Test
    fun `isNonDialogueTrackLabel detects forced and non-dialogue tracks`() {
        val positiveLabels = listOf(
            listOf("Signs"),
            listOf("Sign"),
            listOf("Songs"),
            listOf("Signs & Songs"),
            listOf("Signs Only"),
            listOf("Signs/Songs"),
            listOf("OP/ED"),
            listOf("OP / ED"),
            listOf("Opening"),
            listOf("Ending"),
            listOf("Titles"),
            listOf("Karaoke"),
            listOf("Foreign Parts Only"),
            listOf("Non-English"),
            listOf("Commentary"),
            listOf("Director's Commentary"),
            listOf("Forced"),
            listOf("eng_forced"),
            listOf("eng_signs"),
            listOf("English (Full Forced)"),
        )

        positiveLabels.forEach { labels ->
            assertTrue(
                "Expected non-dialogue for $labels",
                SubtitleTrackHeuristics.isNonDialogueTrackLabel(labels),
            )
        }
    }

    @Test
    fun `isNonDialogueTrackLabel preserves full dialogue tracks and avoids false positives`() {
        val negativeLabels = listOf(
            emptyList(),
            listOf(""),
            listOf("English"),
            listOf("Indonesian"),
            listOf("English (Full)"),
            listOf("English [Full + Signs]"),
            listOf("Full Dialogue"),
            listOf("Sign Language"),
            listOf("Indonesian Subtitles"),
            listOf("English (Dialogue)"),
            listOf("English (Complete)"),
            listOf("Design"),
            listOf("SDH"),
        )

        negativeLabels.forEach { labels ->
            assertFalse(
                "Expected full dialogue for $labels",
                SubtitleTrackHeuristics.isNonDialogueTrackLabel(labels),
            )
        }
    }

    @Test
    fun `AddonSubtitleFailover skips failed urls and prioritizes retimable formats`() {
        val ttml = sub(id = "1", url = "https://example.com/1.ttml", lang = "id")
        val srt1 = sub(id = "2", url = "https://example.com/2.srt", lang = "id")
        val srt2 = sub(id = "3", url = "https://example.com/3.srt", lang = "id")
        val otherLang = sub(id = "4", url = "https://example.com/4.srt", lang = "en")

        val first = AddonSubtitleFailover.selectNextCandidate(
            candidates = listOf(ttml, otherLang, srt1, srt2),
            targetLanguage = "id",
            failedUrls = emptySet(),
            attemptsSoFar = 0,
            matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
        )
        assertEquals(srt1, first)

        val second = AddonSubtitleFailover.selectNextCandidate(
            candidates = listOf(ttml, otherLang, srt1, srt2),
            targetLanguage = "id",
            failedUrls = setOf(srt1.url),
            attemptsSoFar = 1,
            matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
        )
        assertEquals(srt2, second)
    }

    @Test
    fun `AddonSubtitleFailover stops cleanly at maxExtraAttempts and honors forced filter`() {
        val forced = sub(id = "f", url = "https://example.com/forced.srt", lang = "id", addonName = "OpenSubs Forced")
        val normal = sub(id = "n", url = "https://example.com/normal.srt", lang = "id")

        val capped = AddonSubtitleFailover.selectNextCandidate(
            candidates = listOf(normal),
            targetLanguage = "id",
            failedUrls = emptySet(),
            attemptsSoFar = AddonSubtitleFailover.MAX_EXTRA_STARTUP_ATTEMPTS,
            matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
        )
        assertNull(capped)

        val filtered = AddonSubtitleFailover.selectNextCandidate(
            candidates = listOf(forced, normal),
            targetLanguage = "id",
            failedUrls = emptySet(),
            attemptsSoFar = 0,
            useForcedSubtitles = true,
            isForced = { it.addonName.contains("forced", ignoreCase = true) },
            matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
        )
        assertEquals(normal, filtered)
    }

    @Test
    fun `StartupAddonSubtitleFailoverTracker isolates stream urls and clears cleanly`() {
        val owner = Any()
        try {
            val recorded = StartupAddonSubtitleFailoverTracker.recordFailure(
                owner = owner,
                streamUrl = "https://stream.example/a.mkv",
                failedUrl = "https://sub.example/1.srt",
            )
            assertEquals(setOf("https://sub.example/1.srt"), recorded)
            assertEquals(
                setOf("https://sub.example/1.srt"),
                StartupAddonSubtitleFailoverTracker.failedUrls(owner, "https://stream.example/a.mkv"),
            )
            assertTrue(
                StartupAddonSubtitleFailoverTracker.failedUrls(owner, "https://stream.example/b.mkv").isEmpty(),
            )

            val resetOnNewStream = StartupAddonSubtitleFailoverTracker.recordFailure(
                owner = owner,
                streamUrl = "https://stream.example/b.mkv",
                failedUrl = "https://sub.example/2.srt",
            )
            assertEquals(setOf("https://sub.example/2.srt"), resetOnNewStream)
        } finally {
            StartupAddonSubtitleFailoverTracker.clear(owner)
        }
        assertTrue(
            StartupAddonSubtitleFailoverTracker.failedUrls(owner, "https://stream.example/b.mkv").isEmpty(),
        )
    }

    private fun sub(
        id: String,
        url: String,
        lang: String,
        addonName: String = "TestAddon",
    ) = Subtitle(
        id = id,
        url = url,
        lang = lang,
        addonName = addonName,
        addonLogo = null,
    )
}
