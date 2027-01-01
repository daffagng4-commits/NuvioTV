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
    fun `isNonDialogueAddonSubtitle checks id and url filename without generic addon false positives`() {
        val signsByUrl = sub(
            id = "42",
            url = "https://subs.example/download?filename=Anime.S01E01.Signs%20%26%20Songs.srt",
            lang = "en",
            addonName = "OpenSubtitles",
        )
        val forcedById = sub(
            id = "eng_forced_99",
            url = "https://subs.example/99.srt",
            lang = "en",
            addonName = "SubDL",
        )
        val normalSub = sub(
            id = "100",
            url = "https://subs.example/Indonesian.Subtitles.Full.srt",
            lang = "id",
            addonName = "OpenSubtitles v3",
        )

        assertTrue(SubtitleTrackHeuristics.isNonDialogueAddonSubtitle(signsByUrl))
        assertTrue(SubtitleTrackHeuristics.isNonDialogueAddonSubtitle(forcedById))
        assertFalse(SubtitleTrackHeuristics.isNonDialogueAddonSubtitle(normalSub))
    }

    @Test
    fun `AddonSubtitleFailover skips forced and signs when useForcedSubtitles is false`() {
        val forced = sub(id = "f", url = "https://example.com/forced.srt", lang = "id", addonName = "OpenSubs Forced")
        val signs = sub(id = "s", url = "https://example.com/Anime.Signs.Only.srt", lang = "id", addonName = "SubDL")
        val normal = sub(id = "n", url = "https://example.com/normal.srt", lang = "id")

        val picked = AddonSubtitleFailover.selectNextCandidate(
            candidates = listOf(forced, signs, normal),
            targetLanguage = "id",
            failedUrls = emptySet(),
            attemptsSoFar = 0,
            useForcedSubtitles = false,
            isForced = SubtitleTrackHeuristics::isNonDialogueAddonSubtitle,
            matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
        )
        assertEquals(normal, picked)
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
    fun `AddonSubtitleFailover allows up to 5 extra attempts without repeating failed urls`() {
        assertEquals(5, AddonSubtitleFailover.MAX_EXTRA_STARTUP_ATTEMPTS)
        val candidates = (0..6).map { i ->
            sub(id = "s$i", url = "https://example.com/s$i.srt", lang = "id")
        }
        val failed = mutableSetOf(candidates[0].url)
        val tried = mutableListOf<String>()
        for (attempt in 0 until AddonSubtitleFailover.MAX_EXTRA_STARTUP_ATTEMPTS) {
            val next = AddonSubtitleFailover.selectNextCandidate(
                candidates = candidates,
                targetLanguage = "id",
                failedUrls = failed,
                attemptsSoFar = attempt,
                matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
            )
            requireNotNull(next)
            tried.add(next.id)
            failed.add(next.url)
        }
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), tried)

        val capped = AddonSubtitleFailover.selectNextCandidate(
            candidates = candidates,
            targetLanguage = "id",
            failedUrls = failed,
            attemptsSoFar = AddonSubtitleFailover.MAX_EXTRA_STARTUP_ATTEMPTS,
            matchesLanguage = { lang, target -> lang.equals(target, ignoreCase = true) },
        )
        assertNull(capped)
    }

    @Test
    fun `rankAddonSubtitlesForStream prioritizes BluRay Judas srt over generic WEB-DL and ttml`() {
        val streamHint = "Fullmetal.Alchemist.S01E01.1080p.BluRay.x265-Judas.mkv"
        val webDlSrt = sub(
            id = "web",
            url = "https://example.com/Fullmetal.Alchemist.S01E01.1080p.WEB-DL.srt",
            lang = "id",
        )
        val ttmlMatch = sub(
            id = "ttml",
            url = "https://example.com/Fullmetal.Alchemist.S01E01.1080p.BluRay.x265-Judas.ttml",
            lang = "id",
        )
        val blurayJudasSrt = sub(
            id = "judas",
            url = "https://example.com/Fullmetal.Alchemist.S01E01.1080p.BluRay.x265-Judas.srt",
            lang = "id",
        )

        val ranked = rankAddonSubtitlesForStream(
            candidates = listOf(ttmlMatch, webDlSrt, blurayJudasSrt),
            streamHint = streamHint,
        )
        assertEquals(listOf("judas", "web", "ttml"), ranked.map { it.id })
    }

    @Test
    fun `SubtitleQualityValidator rejects watermark-only and sparse long-video subtitles`() {
        val adsOnly = listOf(
            cue(1_000, 3_000, "Downloaded from OpenSubtitles.org"),
            cue(4_000, 6_000, "Support us and become VIP member"),
            cue(7_000, 9_000, "Advertise your product or brand here"),
            cue(10_000, 12_000, "Synced and corrected by Subscene"),
            cue(13_000, 15_000, "https://example.com"),
        )
        assertEquals(
            SubtitleRejectReason.EMPTY,
            SubtitleQualityValidator.validate(adsOnly, 45 * 60_000L, "id"),
        )

        val sparse = (1..6).map { i ->
            cue(i * 60_000L, i * 60_000L + 2_000L, "Tanda bab $i di layar")
        }
        assertEquals(
            SubtitleRejectReason.TOO_FEW_DIALOGUE_CUES,
            SubtitleQualityValidator.validate(sparse, 24 * 60_000L, "id"),
        )
    }

    @Test
    fun `SubtitleQualityValidator allows short clips and unknown durations`() {
        val shortCues = (1..4).map { i ->
            cue(i * 15_000L, i * 15_000L + 2_000L, "Halo apa kabar semuanya $i")
        }
        assertEquals(
            SubtitleRejectReason.OK,
            SubtitleQualityValidator.validate(shortCues, 3 * 60_000L, "id"),
        )
        assertEquals(
            SubtitleRejectReason.OK,
            SubtitleQualityValidator.validate(shortCues, 0L, "id"),
        )
    }

    @Test
    fun `SubtitleQualityValidator rejects truncated and out-of-range subtitles`() {
        val truncated = (0 until 20).map { i ->
            cue(i * 5_000L, i * 5_000L + 2_000L, "Kalimat dialog normal nomor $i")
        }
        assertEquals(
            SubtitleRejectReason.TRUNCATED_OR_OUT_OF_RANGE,
            SubtitleQualityValidator.validate(truncated, 60 * 60_000L, "id"),
        )

        val outOfRange = (0 until 20).map { i ->
            cue(70 * 60_000L + i * 5_000L, 70 * 60_000L + i * 5_000L + 2_000L, "Kalimat di luar durasi $i")
        }
        assertEquals(
            SubtitleRejectReason.TRUNCATED_OR_OUT_OF_RANGE,
            SubtitleQualityValidator.validate(outOfRange, 60 * 60_000L, "id"),
        )
    }

    @Test
    fun `SubtitleQualityValidator rejects wrong script and garbled mojibake`() {
        val wrongScript = (0 until 15).map { i ->
            cue(i * 180_000L, i * 180_000L + 2_000L, "مرحبا كيف حالك اليوم يا صديقي")
        }
        assertEquals(
            SubtitleRejectReason.GARBLED_OR_WRONG_SCRIPT,
            SubtitleQualityValidator.validate(wrongScript, 45 * 60_000L, "id"),
        )

        val garbled = (0 until 15).map { i ->
            cue(i * 180_000L, i * 180_000L + 2_000L, "???? \uFFFD\uFFFD\uFFFD ???? \uFFFD\uFFFD\uFFFD")
        }
        assertEquals(
            SubtitleRejectReason.GARBLED_OR_WRONG_SCRIPT,
            SubtitleQualityValidator.validate(garbled, 45 * 60_000L, "id"),
        )
    }

    @Test
    fun `SubtitleQualityValidator accepts normal Indonesian dialogue spread across full video`() {
        val normal = (0 until 30).map { i ->
            val start = i * 85_000L
            cue(start, start + 2_500L, "Kita harus segera pergi sebelum malam tiba nomor $i")
        }
        assertEquals(
            SubtitleRejectReason.OK,
            SubtitleQualityValidator.validate(normal, 45 * 60_000L, "id"),
        )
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

    private fun cue(startMs: Long, endMs: Long, text: String) =
        SubtitleCueSample(startMs = startMs, endMs = endMs, text = text)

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
