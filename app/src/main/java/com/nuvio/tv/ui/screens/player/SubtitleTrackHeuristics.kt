package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.audiosync.prioritizeRetimableSubtitles
import java.net.URLDecoder
import java.util.Locale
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

    /**
     * Checks whether an external addon [subtitle] is forced or non-dialogue based on its ID and
     * URL filename/query hints, avoiding false positives from generic addon names.
     */
    fun isNonDialogueAddonSubtitle(subtitle: Subtitle): Boolean {
        val labels = extractAddonSubtitleLabels(subtitle)
        return isNonDialogueTrackLabel(labels) ||
            subtitle.addonName.contains("forced", ignoreCase = true)
    }

    internal fun extractAddonSubtitleLabels(subtitle: Subtitle): List<String> {
        val result = mutableListOf<String>()
        if (subtitle.id.isNotBlank()) result.add(subtitle.id)
        val url = subtitle.url
        if (url.isNotBlank()) {
            val withoutFragment = url.substringBefore('#')
            val pathPart = withoutFragment.substringBefore('?')
            val lastSegment = pathPart.substringAfterLast('/')
            if (lastSegment.isNotBlank()) {
                result.add(safeUrlDecode(lastSegment))
            }
            val queryPart = withoutFragment.substringAfter('?', missingDelimiterValue = "")
            if (queryPart.isNotBlank()) {
                for (pair in queryPart.split('&')) {
                    val key = pair.substringBefore('=').lowercase(Locale.ROOT)
                    if (key in FILENAME_QUERY_KEYS) {
                        val rawVal = pair.substringAfter('=', missingDelimiterValue = "")
                        if (rawVal.isNotBlank()) {
                            result.add(safeUrlDecode(rawVal))
                        }
                    }
                }
            }
        }
        return result
    }

    private val FILENAME_QUERY_KEYS = setOf("filename", "file", "name", "title")

    private fun safeUrlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}

private enum class ReleaseSourceFamily {
    BLURAY,
    WEBDL,
    WEBRIP,
    HDTV,
    DVDRIP,
    CAM,
}

private data class StreamReleaseTokens(
    val source: ReleaseSourceFamily?,
    val resolution: String?,
    val releaseGroup: String?,
    val extraTokens: Set<String>,
)

private val RELEASE_STOPWORDS = setOf(
    "the", "and", "for", "with", "sub", "subs", "subtitle", "subtitles", "srt", "vtt", "ass", "ssa",
    "ttml", "xml", "eng", "english", "ind", "indo", "indonesian", "jpn", "kor", "spa", "fra", "deu",
    "mkv", "mp4", "avi", "mov", "wmv", "x264", "x265", "h264", "h265", "hevc", "avc", "aac", "ac3",
    "eac3", "dts", "ddp", "dd5", "flac", "opus", "10bit", "8bit", "hdr", "hdr10", "dv", "dovi",
    "1080p", "2160p", "720p", "480p", "4k", "uhd", "bluray", "bdrip", "brrip", "remux", "web", "dl",
    "webdl", "webrip", "hdtv", "dvdrip", "cam", "camrip", "hdcam", "telesync", "dual", "multi",
    "audio", "repack", "proper", "extended", "unrated", "directors", "cut", "internal", "nf",
    "amzn", "dsnp", "hmax", "atvp", "pcok",
)

private val SOURCE_PATTERNS: List<Pair<ReleaseSourceFamily, Regex>> = listOf(
    ReleaseSourceFamily.BLURAY to Regex("\\b(blu[\\s._-]?ray|bdrip|brrip|remux)\\b", RegexOption.IGNORE_CASE),
    ReleaseSourceFamily.WEBDL to Regex("\\bweb[\\s._-]?dl\\b", RegexOption.IGNORE_CASE),
    ReleaseSourceFamily.WEBRIP to Regex("\\bweb[\\s._-]?rip\\b", RegexOption.IGNORE_CASE),
    ReleaseSourceFamily.HDTV to Regex("\\bhdtv\\b", RegexOption.IGNORE_CASE),
    ReleaseSourceFamily.DVDRIP to Regex("\\bdvd[\\s._-]?rip\\b", RegexOption.IGNORE_CASE),
    ReleaseSourceFamily.CAM to Regex("\\b(cam|camrip|hdcam|telesync)\\b", RegexOption.IGNORE_CASE),
)

private val RESOLUTION_PATTERNS: List<Pair<String, Regex>> = listOf(
    "2160p" to Regex("\\b(2160p|4k)\\b", RegexOption.IGNORE_CASE),
    "1080p" to Regex("\\b1080p\\b", RegexOption.IGNORE_CASE),
    "720p" to Regex("\\b720p\\b", RegexOption.IGNORE_CASE),
)

private val RELEASE_GROUP_REGEX = Regex(
    "-([A-Za-z0-9][A-Za-z0-9_-]{1,24})(?=\\.(?:mkv|mp4|avi|mov|srt|vtt|ass|ssa|ttml)(?:\\b|$)|[\\s\\[\\]()\\n]|$)",
    RegexOption.IGNORE_CASE,
)

private val VIDEO_EXT_STRIP_REGEX = Regex("\\.(mkv|mp4|avi|mov|srt|vtt|ass|ssa|ttml)$", RegexOption.IGNORE_CASE)

private fun detectSourceFamily(text: String): ReleaseSourceFamily? =
    SOURCE_PATTERNS.firstOrNull { (_, pattern) -> pattern.containsMatchIn(text) }?.first

private fun detectResolution(text: String): String? =
    RESOLUTION_PATTERNS.firstOrNull { (_, pattern) -> pattern.containsMatchIn(text) }?.first

private fun extractStreamReleaseTokens(streamHint: String): StreamReleaseTokens {
    val source = detectSourceFamily(streamHint)
    val resolution = detectResolution(streamHint)
    val cleanedForGroup = streamHint
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('/')
        .replace(Regex("(?i)\\bweb-dl\\b"), "webdl")
        .replace(Regex("(?i)\\bblu-ray\\b"), "bluray")
        .replace(Regex("(?i)\\bweb-rip\\b"), "webrip")
        .replace(Regex("(?i)\\bdvd-rip\\b"), "dvdrip")
    val candidateGroup = RELEASE_GROUP_REGEX.findAll(cleanedForGroup)
        .map { it.groupValues[1].trim() }
        .lastOrNull { group ->
            val lower = group.lowercase(Locale.ROOT)
            lower.length >= 3 && lower !in RELEASE_STOPWORDS && !lower.all(Char::isDigit)
        }
    val extraTokens = cleanedForGroup
        .replace(VIDEO_EXT_STRIP_REGEX, "")
        .split(Regex("[^A-Za-z0-9]+"))
        .asSequence()
        .map { it.lowercase(Locale.ROOT) }
        .filter { tok ->
            tok.length >= 3 &&
                tok !in RELEASE_STOPWORDS &&
                !tok.all(Char::isDigit) &&
                tok != candidateGroup?.lowercase(Locale.ROOT)
        }
        .toSet()
    return StreamReleaseTokens(
        source = source,
        resolution = resolution,
        releaseGroup = candidateGroup?.lowercase(Locale.ROOT),
        extraTokens = extraTokens,
    )
}

private fun releaseMatchScore(subtitle: Subtitle, streamInfo: StreamReleaseTokens?): Int {
    var score = 0
    if (subtitle.isStreamProvided) score += 3
    if (streamInfo == null) return score

    val subHint = (SubtitleTrackHeuristics.extractAddonSubtitleLabels(subtitle) + subtitle.addonName)
        .filter { it.isNotBlank() }
        .joinToString(" ")
    if (subHint.isBlank()) return score

    val subSource = detectSourceFamily(subHint)
    if (streamInfo.source != null && subSource != null) {
        if (streamInfo.source == subSource) {
            score += 4
        } else {
            val streamIsDisc = streamInfo.source == ReleaseSourceFamily.BLURAY
            val subIsDisc = subSource == ReleaseSourceFamily.BLURAY
            val streamIsBroadcast = streamInfo.source in setOf(
                ReleaseSourceFamily.WEBDL,
                ReleaseSourceFamily.WEBRIP,
                ReleaseSourceFamily.HDTV,
            )
            val subIsBroadcast = subSource in setOf(
                ReleaseSourceFamily.WEBDL,
                ReleaseSourceFamily.WEBRIP,
                ReleaseSourceFamily.HDTV,
            )
            if ((streamIsDisc && subIsBroadcast) || (streamIsBroadcast && subIsDisc)) {
                score -= 2
            }
        }
    }

    val subResolution = detectResolution(subHint)
    if (streamInfo.resolution != null && subResolution == streamInfo.resolution) {
        score += 1
    }

    val subLower = subHint.lowercase(Locale.ROOT)
    val group = streamInfo.releaseGroup
    if (group != null) {
        val groupPattern = Regex("\\b${Regex.escape(group)}\\b", RegexOption.IGNORE_CASE)
        if (groupPattern.containsMatchIn(subLower)) {
            score += 5
        }
    }

    var extraMatches = 0
    for (token in streamInfo.extraTokens) {
        if (extraMatches >= 3) break
        val tokenPattern = Regex("\\b${Regex.escape(token)}\\b", RegexOption.IGNORE_CASE)
        if (tokenPattern.containsMatchIn(subLower)) {
            extraMatches++
        }
    }
    score += extraMatches
    return score
}

internal fun computeReleaseMatchScore(subtitle: Subtitle, streamHint: String?): Int {
    val streamInfo = streamHint?.takeIf { it.isNotBlank() }?.let(::extractStreamReleaseTokens)
    return releaseMatchScore(subtitle, streamInfo)
}

/**
 * Ranks addon subtitles primarily by retimable format tier ([prioritizeRetimableSubtitles]),
 * then stably by release match score against [streamHint] (source family, resolution,
 * release group, and [Subtitle.isStreamProvided]).
 */
internal fun rankAddonSubtitlesForStream(
    candidates: List<Subtitle>,
    streamHint: String?,
): List<Subtitle> {
    if (candidates.size <= 1) return candidates
    val formatOrdered = prioritizeRetimableSubtitles(candidates)
    val streamInfo = streamHint?.takeIf { it.isNotBlank() }?.let(::extractStreamReleaseTokens)
    val indexBySubtitle = HashMap<Subtitle, Int>(formatOrdered.size)
    val tierByUrl = HashMap<String, Int>(formatOrdered.size)
    formatOrdered.forEachIndexed { idx, sub ->
        indexBySubtitle[sub] = idx
        tierByUrl[sub.url] = formatTierForRanking(sub.url)
    }
    return formatOrdered.sortedWith(
        compareBy<Subtitle> { tierByUrl[it.url] ?: 1 }
            .thenByDescending { releaseMatchScore(it, streamInfo) }
            .thenBy { indexBySubtitle[it] ?: 0 },
    )
}

private val RANK_RETIMABLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")
private val RANK_NON_RETIMABLE_EXTENSIONS = setOf("ttml", "xml", "dfxp", "smi", "idx", "sub")

private fun formatTierForRanking(url: String): Int {
    val path = url.substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
    val extension = path.substringAfterLast('/').substringAfterLast('.', missingDelimiterValue = "")
    return when {
        extension in RANK_RETIMABLE_EXTENSIONS -> 0
        extension in RANK_NON_RETIMABLE_EXTENSIONS -> 2
        else -> 1
    }
}

/**
 * Pure selector for picking the next healthy addon subtitle candidate at startup when the
 * previous candidate failed to download, parsed zero cues, or failed quality validation.
 */
internal object AddonSubtitleFailover {
    const val MAX_EXTRA_STARTUP_ATTEMPTS = 5

    fun selectNextCandidate(
        candidates: List<Subtitle>,
        targetLanguage: String,
        failedUrls: Set<String>,
        attemptsSoFar: Int,
        maxExtraAttempts: Int = MAX_EXTRA_STARTUP_ATTEMPTS,
        useForcedSubtitles: Boolean = false,
        isForced: (Subtitle) -> Boolean = { false },
        streamHint: String? = null,
        matchesLanguage: (String, String) -> Boolean,
    ): Subtitle? {
        if (attemptsSoFar >= maxExtraAttempts) return null
        return rankAddonSubtitlesForStream(candidates, streamHint).firstOrNull { subtitle ->
            subtitle.url !in failedUrls &&
                (useForcedSubtitles || !isForced(subtitle)) &&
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
