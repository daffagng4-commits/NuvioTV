package com.nuvio.tv.ui.screens.player.audiosync

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncCandidateScope
import com.nuvio.tv.ui.screens.player.autosync.SubtitleLanguageMatching
import java.util.WeakHashMap

private val RETIMABLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")
private val NON_RETIMABLE_EXTENSIONS = setOf("ttml", "xml", "dfxp", "smi", "idx", "sub")

private fun subtitleFormatTier(url: String): Int {
    val path = url
        .substringBefore('#')
        .substringBefore('?')
        .lowercase()
    val lastSegment = path.substringAfterLast('/')
    val extension = lastSegment.substringAfterLast('.', missingDelimiterValue = "")
    return when {
        extension in RETIMABLE_EXTENSIONS -> 0
        extension in NON_RETIMABLE_EXTENSIONS -> 2
        else -> 1
    }
}

/**
 * Orders subtitles with retimable text formats (SRT/VTT/ASS/SSA) ahead of unknown formats
 * and non-retimable formats (TTML/XML/DFXP/SMI/IDX/SUB). Preserves relative order within
 * each tier and drops zero candidates.
 */
internal fun prioritizeRetimableSubtitles(candidates: List<Subtitle>): List<Subtitle> =
    candidates.sortedBy { subtitleFormatTier(it.url) }

/** Lightweight embedded track projection so fallback selection stays testable on JVM. */
internal data class EmbeddedTrackRef(
    val index: Int,
    val language: String?,
    val isForced: Boolean,
)

internal sealed interface SecondaryFallbackAction {
    data object None : SecondaryFallbackAction
    data class SelectEmbeddedTrack(val trackIndex: Int) : SecondaryFallbackAction
    data class RunAddonSubtitle(val subtitle: Subtitle) : SecondaryFallbackAction
}

/**
 * Chooses a secondary-language fallback after primary startup AutoSync and Audio Sync fail.
 * Runs exclusively for [AutoSyncCandidateScope.STARTUP_SEARCH], never for manual picks or
 * restored selections, and never loops once [fallbackAlreadyAttempted] is true.
 */
internal fun decideSecondaryFallback(
    scope: AutoSyncCandidateScope,
    primaryLang: String,
    secondaryLang: String?,
    embeddedTracks: List<EmbeddedTrackRef>,
    addonSubtitles: List<Subtitle>,
    fallbackAlreadyAttempted: Boolean,
): SecondaryFallbackAction {
    if (scope != AutoSyncCandidateScope.STARTUP_SEARCH) return SecondaryFallbackAction.None
    if (fallbackAlreadyAttempted) return SecondaryFallbackAction.None

    val rawSecondary = secondaryLang?.trim().orEmpty()
    if (rawSecondary.isBlank()) return SecondaryFallbackAction.None
    val normalizedSecondary = SubtitleLanguageMatching.normalizeLanguageCode(rawSecondary)
    if (normalizedSecondary.isBlank() || normalizedSecondary == "none" || normalizedSecondary == "forced") {
        return SecondaryFallbackAction.None
    }

    val normalizedPrimary = SubtitleLanguageMatching.normalizeLanguageCode(primaryLang)
    if (
        normalizedPrimary.isNotBlank() &&
        (normalizedSecondary == normalizedPrimary ||
            SubtitleLanguageMatching.matchesLanguageCode(primaryLang, normalizedSecondary))
    ) {
        return SecondaryFallbackAction.None
    }

    val embeddedMatch = embeddedTracks.firstOrNull { track ->
        !track.isForced && SubtitleLanguageMatching.matchesLanguageCode(track.language, normalizedSecondary)
    }
    if (embeddedMatch != null) {
        return SecondaryFallbackAction.SelectEmbeddedTrack(embeddedMatch.index)
    }

    val addonMatch = prioritizeRetimableSubtitles(
        addonSubtitles.filter { subtitle ->
            subtitle.url.isNotBlank() &&
                SubtitleLanguageMatching.matchesLanguageCode(subtitle.lang, normalizedSecondary)
        },
    ).firstOrNull()

    return if (addonMatch != null) {
        SecondaryFallbackAction.RunAddonSubtitle(addonMatch)
    } else {
        SecondaryFallbackAction.None
    }
}

/**
 * Tracks whether startup secondary-language fallback has already been attempted for a given
 * controller and stream URL, without adding fields to `PlayerRuntimeController.kt`.
 */
internal object SecondaryFallbackTracker {
    private val lock = Any()
    private val attemptedStreamByOwner = WeakHashMap<Any, String>()

    fun hasAttempted(owner: Any, streamUrl: String): Boolean = synchronized(lock) {
        attemptedStreamByOwner[owner] == streamUrl
    }

    fun markAttempted(owner: Any, streamUrl: String) {
        synchronized(lock) {
            attemptedStreamByOwner[owner] = streamUrl
        }
    }

    fun clear(owner: Any) {
        synchronized(lock) {
            attemptedStreamByOwner.remove(owner)
        }
    }
}
