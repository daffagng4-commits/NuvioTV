package com.nuvio.tv.ui.screens.player.autosync

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.SubtitleSyncCue
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossAddonReferenceBridgeTest {

    private fun sub(id: String, url: String, lang: String, addonName: String = "OpenSubtitles") =
        Subtitle(id = id, url = url, lang = lang, addonName = addonName, addonLogo = null)

    @Test
    fun selectsHighConfidenceEnglishAndRejectsRandomOrNonDialogue() {
        val target = sub("id-1", "https://subs.example/movie.id.srt", "id")
        val streamHint = "Spirited.Away.2001.1080p.BluRay.x265-Judas.mkv"
        val candidates = listOf(
            sub("en-random", "https://subs.example/spirited-away.en.srt", "en"),
            sub("en-signs", "https://subs.example/Spirited.Away.BluRay-Judas.Signs.en.srt", "en"),
            sub("en-ttml", "https://subs.example/Spirited.Away.BluRay-Judas.en.ttml", "en"),
            sub("es-match", "https://subs.example/Spirited.Away.1080p.BluRay-Judas.es.srt", "es"),
            sub("en-match", "https://subs.example/Spirited.Away.1080p.BluRay-Judas.en.srt", "en"),
        )

        val picked = CrossAddonReferenceBridge.selectReferenceCandidates(
            targetSubtitle = target,
            allAddonSubtitles = candidates,
            streamHint = streamHint,
        )
        assertEquals(2, picked.size)
        // English high-confidence release match comes first, Spanish match second.
        assertEquals("en-match", picked[0].subtitle.id)
        assertEquals("es-match", picked[1].subtitle.id)
    }

    @Test
    fun acceptsVideoHashMatchEvenWithoutReleaseGroupTokens() {
        val target = sub("id-1", "https://subs.example/generic.id.srt", "id")
        val hash = "a1b2c3d4e5f60718"
        val candidates = listOf(
            sub("en-nohash", "https://subs.example/other.en.srt", "en"),
            sub("en-hash-$hash", "https://subs.example/file.en.srt", "en"),
        )

        val picked = CrossAddonReferenceBridge.selectReferenceCandidates(
            targetSubtitle = target,
            allAddonSubtitles = candidates,
            streamHint = "Movie.2024.mkv",
            streamVideoHash = hash,
        )
        assertEquals(1, picked.size)
        assertEquals("en-hash-$hash", picked.first().subtitle.id)
    }

    @Test
    fun alignCuesMatchesShiftedDialogueAndRejectsUnrelatedCues() {
        var cursor = 10_000L
        val gaps = longArrayOf(3_200L, 6_400L, 1_800L, 9_500L, 4_100L, 7_700L, 2_500L)
        val durations = longArrayOf(1_600L, 2_800L, 1_200L, 3_100L, 2_000L)
        val reference = List(40) { i ->
            val start = cursor
            val duration = durations[i % durations.size]
            cursor += duration + gaps[i % gaps.size]
            SubtitleSyncCue(startTimeMs = start, endTimeMs = start + duration, text = "Line $i")
        }
        val targetShifted = reference.map { cue ->
            SubtitleSyncCue(
                startTimeMs = cue.startTimeMs - 3_500L,
                endTimeMs = cue.endTimeMs - 3_500L,
                text = "Baris",
            )
        }
        val aligned = CrossAddonReferenceBridge.alignCues(reference, targetShifted, "en")
        assertNotNull(aligned)
        assertTrue(aligned!!.confident)
        assertTrue(abs(aligned.alignmentInterceptMs - 3_500.0) < 350.0)
        assertEquals("cross-addon-bridge:EN", aligned.alignmentSource)

        val unrelated = List(40) { i ->
            val start = 400_000L + i * 19_000L + ((i * 7) % 5) * 1_300L
            SubtitleSyncCue(startTimeMs = start, endTimeMs = start + 900L, text = "Other $i")
        }
        assertNull(CrossAddonReferenceBridge.alignCues(reference, unrelated, "en"))
    }
}
