package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.audiosync.prioritizeRetimableSubtitles
import java.util.WeakHashMap

/**
 * Pure heuristics for identifying non-dialogue subtitle tracks (Signs, Songs, OP/ED, Titles,
 * Karaoke, Foreign Parts, Commentary, Forced) across anime, movies, series, and K-dramas.
 */
internal object SubtitleTrackHeuristics {
    private val forcedPattern = Regex("\\bforced\\b", RegexOption.IGNORE_CASE)
    private val fullDialogueGuardPattern = Regex(
        "\\b(full|dialogue|complete)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val nonDialoguePatterns = listOf(
        // Match Sign/Signs (e.g. "Signs & Songs", "Signs Only") without matching "Design" or "Sign Language".
        Regex("\\bsigns?\\b(?!\\s+language\\b)", RegexOption.IGNORE_CASE),
        Regex("\\bsongs?\\b", RegexOption.IGNORE_CASE),
        Regex("\\bop\\s*/\\s*ed\\b|\\bopening\\b|\\bending\\b|\\bkaraoke\\b", RegexOption.IGNORE_CASE),
        // Match "Title"/"Titles" without matching "Subtitles".
        Regex("\\btitles?\\b", RegexOption.IGNORE_CASE),
        Regex(
            "\\bforeign\\s+parts?\\b|\\bnon[\\s-]*english\\b|\\bcommentary\\b|\\bdirector'?s?\\s+commentary\\b",
            RegexOption.IGNORE_CASE,
        ),
    )

    fun isNonDialogueTrackLabel(texts: List<String>): Boolean {
        val normalized = texts
            .filter { it.isNotBlank() }
            .map { it.replace('_', ' ') }
        if (normalized.isEmpty()) return false
        if (normalized.any { forcedPattern.containsMatchIn(it) }) return true
        if (normalized.any { fullDialogueGuardPattern.containsMatchIn(it) }) return false
        return normalized.any { text ->
            nonDialoguePatterns.any { pattern -> pattern.containsMatchIn(text) }
        }
    }
}

/**
 * Pure selector for picking the next healthy addon subtitle candidate at startup when the
 * previous candidate failed to download or parsed zero dialogue cues.
 */
internal object AddonSubtitleFailover {
    const val MAX_EXTRA_STARTUP_ATTEMPTS = 3

    fun selectNextCandidate(
        candidates: List<Subtitle>,
        targetLanguage: String,
        failedUrls: Set<String>,
        attemptsSoFar: Int,
        maxExtraAttempts: Int = MAX_EXTRA_STARTUP_ATTEMPTS,
        useForcedSubtitles: Boolean = false,
        isForced: (Subtitle) -> Boolean = { false },
        matchesLanguage: (String, String) -> Boolean,
    ): Subtitle? {
        if (attemptsSoFar >= maxExtraAttempts) return null
        return prioritizeRetimableSubtitles(candidates).firstOrNull { subtitle ->
            subtitle.url !in failedUrls &&
                (!useForcedSubtitles || !isForced(subtitle)) &&
                matchesLanguage(subtitle.lang, targetLanguage)
        }
    }
}

/**
 * Tracks failed/empty startup addon subtitle URLs per player owner and active stream URL so
 * auto-selection never loops on the same broken subtitle. Automatically resets on stream change.
 */
internal object StartupAddonSubtitleFailoverTracker {
    private val lock = Any()
    private val failedByOwner = WeakHashMap<Any, Pair<String, MutableSet<String>>>()

    fun recordFailure(owner: Any, streamUrl: String, failedUrl: String): Set<String> =
        synchronized(lock) {
            val current = failedByOwner[owner]
            val set = if (current != null && current.first == streamUrl) {
                current.second
            } else {
                mutableSetOf<String>().also { failedByOwner[owner] = streamUrl to it }
            }
            set.add(failedUrl)
            set.toSet()
        }

    fun failedUrls(owner: Any, streamUrl: String): Set<String> = synchronized(lock) {
        val current = failedByOwner[owner] ?: return@synchronized emptySet()
        if (current.first != streamUrl) emptySet() else current.second.toSet()
    }

    fun clear(owner: Any) {
        synchronized(lock) { failedByOwner.remove(owner) }
    }
}
