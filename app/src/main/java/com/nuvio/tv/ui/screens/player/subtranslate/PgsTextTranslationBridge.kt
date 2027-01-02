package com.nuvio.tv.ui.screens.player.subtranslate

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.SubtitleTrackHeuristics
import com.nuvio.tv.ui.screens.player.TrackInfo
import com.nuvio.tv.ui.screens.player.audiosync.prioritizeRetimableSubtitles
import com.nuvio.tv.ui.screens.player.autosync.SubtitleLanguageMatching
import com.nuvio.tv.ui.screens.player.computeReleaseMatchScore

internal sealed interface PgsBridgeTarget {
    data class EmbeddedTextTrack(val index: Int, val track: TrackInfo) : PgsBridgeTarget
    data class AddonTextSubtitle(val subtitle: Subtitle) : PgsBridgeTarget
    data object None : PgsBridgeTarget
}

/**
 * Pure selector for bridging an image-based subtitle (PGS / VobSub) to the best
 * translatable text subtitle in the same language (or English when unspecified).
 * Zero OCR dependencies, zero network calls.
 */
internal object PgsTextTranslationBridge {
    fun findBridgeTarget(
        sourceLanguage: String?,
        embeddedTracks: List<TrackInfo>,
        addonSubtitles: List<Subtitle>,
        streamHint: String? = null,
    ): PgsBridgeTarget {
        val requestedLang = sourceLanguage?.trim()?.takeIf { it.isNotBlank() }

        val embeddedCandidate = embeddedTracks.withIndex().filter { (_, track) ->
            !SubtitleTranslatePolicy.isImageSubtitleCodec(track.codec) &&
                !track.isForced &&
                !SubtitleTrackHeuristics.isNonDialogueTrackLabel(
                    listOfNotNull(track.name, track.trackId),
                ) &&
                !SubtitleTranslatePolicy.isIndonesianLanguage(track.language)
        }

        val matchedEmbedded = if (requestedLang != null) {
            embeddedCandidate.firstOrNull { (_, track) ->
                SubtitleLanguageMatching.matchesLanguageCode(track.language, requestedLang)
            }
        } else {
            embeddedCandidate.firstOrNull { (_, track) ->
                SubtitleLanguageMatching.matchesLanguageCode(track.language, "en")
            } ?: embeddedCandidate.firstOrNull()
        }
        if (matchedEmbedded != null) {
            return PgsBridgeTarget.EmbeddedTextTrack(
                index = matchedEmbedded.index,
                track = matchedEmbedded.value,
            )
        }

        val addonFiltered = addonSubtitles.filter { sub ->
            sub.url.isNotBlank() &&
                !SubtitleTrackHeuristics.isNonDialogueAddonSubtitle(sub) &&
                !SubtitleTranslatePolicy.isIndonesianLanguage(sub.lang)
        }
        val langMatchedAddons = if (requestedLang != null) {
            addonFiltered.filter { SubtitleLanguageMatching.matchesLanguageCode(it.lang, requestedLang) }
        } else {
            addonFiltered.filter { SubtitleLanguageMatching.matchesLanguageCode(it.lang, "en") }
                .ifEmpty { addonFiltered }
        }
        if (langMatchedAddons.isEmpty()) return PgsBridgeTarget.None

        val prioritized = prioritizeRetimableSubtitles(langMatchedAddons)
        val bestAddon = prioritized.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Subtitle>> { (_, sub) ->
                    computeReleaseMatchScore(sub, streamHint)
                }.thenBy { (idx, _) -> idx },
            )
            .firstOrNull()
            ?.value
            ?: return PgsBridgeTarget.None

        return PgsBridgeTarget.AddonTextSubtitle(bestAddon)
    }
}
