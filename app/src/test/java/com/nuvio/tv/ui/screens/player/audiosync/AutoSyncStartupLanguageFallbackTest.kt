package com.nuvio.tv.ui.screens.player.audiosync

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncCandidateScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSyncStartupLanguageFallbackTest {
    private fun sub(id: String, lang: String, url: String) = Subtitle(
        id = id,
        url = url,
        lang = lang,
        addonName = "test",
        addonLogo = null,
    )

    @Test
    fun primarySuccessOrUnavailableSecondary_returnsNone() {
        val idTracks = listOf(EmbeddedTrackRef(index = 0, language = "id", isForced = false))
        val enAddons = listOf(sub("en1", "en", "https://example.com/en.srt"))

        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.STARTUP_SEARCH,
                primaryLang = "id",
                secondaryLang = "ind",
                embeddedTracks = idTracks,
                addonSubtitles = enAddons,
                fallbackAlreadyAttempted = false,
            ),
        )
        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.STARTUP_SEARCH,
                primaryLang = "id",
                secondaryLang = null,
                embeddedTracks = listOf(EmbeddedTrackRef(index = 1, language = "en", isForced = false)),
                addonSubtitles = enAddons,
                fallbackAlreadyAttempted = false,
            ),
        )
        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.STARTUP_SEARCH,
                primaryLang = "id",
                secondaryLang = "none",
                embeddedTracks = listOf(EmbeddedTrackRef(index = 1, language = "en", isForced = false)),
                addonSubtitles = enAddons,
                fallbackAlreadyAttempted = false,
            ),
        )
        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.STARTUP_SEARCH,
                primaryLang = "id",
                secondaryLang = "forced",
                embeddedTracks = listOf(EmbeddedTrackRef(index = 1, language = "en", isForced = false)),
                addonSubtitles = enAddons,
                fallbackAlreadyAttempted = false,
            ),
        )
        // Not exhausted yet / no matching secondary language available.
        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.STARTUP_SEARCH,
                primaryLang = "id",
                secondaryLang = "en",
                embeddedTracks = idTracks,
                addonSubtitles = listOf(sub("id1", "id", "https://example.com/id.srt")),
                fallbackAlreadyAttempted = false,
            ),
        )
    }

    @Test
    fun primaryFailsWithEmbeddedSecondary_prefersNonForcedOverForced() {
        val action = decideSecondaryFallback(
            scope = AutoSyncCandidateScope.STARTUP_SEARCH,
            primaryLang = "id",
            secondaryLang = "en",
            embeddedTracks = listOf(
                EmbeddedTrackRef(index = 0, language = "id", isForced = false),
                EmbeddedTrackRef(index = 1, language = "en", isForced = true),
                EmbeddedTrackRef(index = 2, language = "eng", isForced = false),
            ),
            addonSubtitles = listOf(sub("en1", "en", "https://example.com/en.srt")),
            fallbackAlreadyAttempted = false,
        )

        assertEquals(SecondaryFallbackAction.SelectEmbeddedTrack(2), action)
    }

    @Test
    fun primaryFailsWithAddonSecondary_selectsBestFormatAndNeverLoops() {
        val enTtml = sub("en-ttml", "en", "https://example.com/en.ttml")
        val enVtt = sub("en-vtt", "eng", "https://example.com/en.VTT?token=1#top")
        val forcedOnly = listOf(EmbeddedTrackRef(index = 0, language = "en", isForced = true))
        val addons = listOf(
            sub("id1", "id", "https://example.com/id.srt"),
            enTtml,
            enVtt,
        )

        val firstAction = decideSecondaryFallback(
            scope = AutoSyncCandidateScope.STARTUP_SEARCH,
            primaryLang = "id",
            secondaryLang = "en",
            embeddedTracks = forcedOnly,
            addonSubtitles = addons,
            fallbackAlreadyAttempted = false,
        )
        assertEquals(SecondaryFallbackAction.RunAddonSubtitle(enVtt), firstAction)

        val secondAction = decideSecondaryFallback(
            scope = AutoSyncCandidateScope.STARTUP_SEARCH,
            primaryLang = "id",
            secondaryLang = "en",
            embeddedTracks = forcedOnly,
            addonSubtitles = addons,
            fallbackAlreadyAttempted = true,
        )
        assertEquals(SecondaryFallbackAction.None, secondAction)

        val owner = Any()
        val stream1 = "https://example.com/stream-1.mkv"
        val stream2 = "https://example.com/stream-2.mkv"
        assertFalse(SecondaryFallbackTracker.hasAttempted(owner, stream1))
        SecondaryFallbackTracker.markAttempted(owner, stream1)
        assertTrue(SecondaryFallbackTracker.hasAttempted(owner, stream1))
        assertFalse(SecondaryFallbackTracker.hasAttempted(owner, stream2))
        SecondaryFallbackTracker.clear(owner)
        assertFalse(SecondaryFallbackTracker.hasAttempted(owner, stream1))
    }

    @Test
    fun selectedOnlyAndSelectedThenSearch_neverSwitchToSecondary() {
        val embedded = listOf(EmbeddedTrackRef(index = 1, language = "en", isForced = false))
        val addons = listOf(sub("en1", "en", "https://example.com/en.srt"))

        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.SELECTED_ONLY,
                primaryLang = "id",
                secondaryLang = "en",
                embeddedTracks = embedded,
                addonSubtitles = addons,
                fallbackAlreadyAttempted = false,
            ),
        )
        assertEquals(
            SecondaryFallbackAction.None,
            decideSecondaryFallback(
                scope = AutoSyncCandidateScope.SELECTED_THEN_SEARCH,
                primaryLang = "id",
                secondaryLang = "en",
                embeddedTracks = embedded,
                addonSubtitles = addons,
                fallbackAlreadyAttempted = false,
            ),
        )
    }

    @Test
    fun prioritizeRetimableSubtitles_ordersByTierStablyAndDropsNothing() {
        val ttml1 = sub("ttml1", "id", "https://example.com/a.ttml")
        val unknown1 = sub("unk1", "id", "https://example.com/download?id=1")
        val ass1 = sub("ass1", "id", "https://example.com/b.ASS?sig=xyz#line")
        val xml1 = sub("xml1", "id", "https://example.com/c.xml")
        val srt1 = sub("srt1", "id", "https://example.com/d.srt")
        val dfxp1 = sub("dfxp1", "id", "https://example.com/e.dfxp")
        val unknown2 = sub("unk2", "id", "https://example.com/sub.txt")
        val vtt1 = sub("vtt1", "id", "https://example.com/f.vtt?v=2")
        val ssa1 = sub("ssa1", "id", "https://example.com/g.ssa")
        val smi1 = sub("smi1", "id", "https://example.com/h.smi")
        val idx1 = sub("idx1", "id", "https://example.com/i.idx")
        val sub1 = sub("sub1", "id", "https://example.com/j.sub")

        val input = listOf(ttml1, unknown1, ass1, xml1, srt1, dfxp1, unknown2, vtt1, ssa1, smi1, idx1, sub1)
        val result = prioritizeRetimableSubtitles(input)

        assertEquals(input.size, result.size)
        assertEquals(
            listOf(
                ass1, srt1, vtt1, ssa1,
                unknown1, unknown2,
                ttml1, xml1, dfxp1, smi1, idx1, sub1,
            ),
            result,
        )
    }
}
