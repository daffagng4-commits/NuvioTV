package com.nuvio.tv.ui.screens.player.subtranslate

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PgsTextTranslationBridgeTest {

    private fun track(
        id: String,
        name: String,
        lang: String,
        codec: String,
        forced: Boolean = false,
    ) = TrackInfo(
        index = 0,
        name = name,
        language = lang,
        isSelected = false,
        trackId = id,
        codec = codec,
        isForced = forced,
    )

    private fun sub(id: String, url: String, lang: String, addon: String = "OpenSubtitles") =
        Subtitle(id = id, url = url, lang = lang, addonName = addon, addonLogo = null)

    @Test
    fun prefersEmbeddedTextTrackOverAddonWhenSameLanguage() {
        val tracks = listOf(
            track("1", "English PGS", "en", "application/pgs"),
            track("2", "English Forced", "en", "application/x-subrip", forced = true),
            track("3", "English Signs", "en", "text/x-ssa"),
            track("4", "English Full", "en", "application/x-subrip"),
        )
        val addons = listOf(
            sub("a1", "https://subs.example/movie.en.srt", "en"),
        )

        val target = PgsTextTranslationBridge.findBridgeTarget(
            sourceLanguage = "en",
            embeddedTracks = tracks,
            addonSubtitles = addons,
        )
        assertTrue(target is PgsBridgeTarget.EmbeddedTextTrack)
        assertEquals(3, (target as PgsBridgeTarget.EmbeddedTextTrack).index)
    }

    @Test
    fun fallsBackToBestMatchingRetimableAddonSubtitleWhenNoEmbeddedText() {
        val tracks = listOf(
            track("1", "English PGS", "en", "application/pgs"),
            track("2", "Indonesian SRT", "id", "application/x-subrip"),
        )
        val addons = listOf(
            sub("signs", "https://subs.example/Movie.1080p.BluRay.Signs.en.srt", "en"),
            sub("id-1", "https://subs.example/Movie.1080p.BluRay.id.srt", "id"),
            sub("generic", "https://subs.example/generic.en.srt", "en"),
            sub("release", "https://subs.example/Movie.2024.1080p.BluRay-Judas.en.srt", "en"),
        )

        val target = PgsTextTranslationBridge.findBridgeTarget(
            sourceLanguage = "en",
            embeddedTracks = tracks,
            addonSubtitles = addons,
            streamHint = "Movie.2024.1080p.BluRay-Judas.mkv",
        )
        assertTrue(target is PgsBridgeTarget.AddonTextSubtitle)
        assertEquals("release", (target as PgsBridgeTarget.AddonTextSubtitle).subtitle.id)
    }

    @Test
    fun returnsNoneWhenOnlyImageOrIndonesianSubtitlesExist() {
        val tracks = listOf(
            track("1", "English PGS", "en", "application/pgs"),
            track("2", "English VobSub", "en", "application/vobsub"),
        )
        val addons = listOf(
            sub("id-1", "https://subs.example/movie.id.srt", "id"),
        )

        val target = PgsTextTranslationBridge.findBridgeTarget(
            sourceLanguage = "en",
            embeddedTracks = tracks,
            addonSubtitles = addons,
        )
        assertEquals(PgsBridgeTarget.None, target)
    }
}
