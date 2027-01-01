package com.nuvio.tv.ui.screens.player

import java.util.Locale

internal data class SubtitleCueSample(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

internal enum class SubtitleRejectReason {
    OK,
    EMPTY,
    TOO_FEW_DIALOGUE_CUES,
    TRUNCATED_OR_OUT_OF_RANGE,
    GARBLED_OR_WRONG_SCRIPT,
}

/**
 * Fast (<5 ms, zero extra network) subtitle quality validator used strictly during startup
 * auto-selection to reject watermark-only, signs-only, truncated, out-of-range, mojibake,
 * or wrong-script addon subtitles. Never blocks manual user selections.
 */
internal object SubtitleQualityValidator {
    private val markupTagRegex = Regex("<[^>]*>|\\{[^}]*\\}")
    private val repeatedQuestionRegex = Regex("\\?{3,}")

    private val watermarkKeywords = listOf(
        "opensubtitles",
        "subscene",
        "subdl",
        "addic7ed",
        "subtitled by",
        "synced and corrected",
        "sync and corrections",
        "translated by",
        "www.",
        "http://",
        "https://",
        "t.me/",
        "support us and become vip",
        "advertise your product",
    )

    private val latinBaseLanguages = setOf(
        "id", "ind", "ms", "msa", "en", "eng", "es", "spa", "fr", "fra", "fre",
        "de", "deu", "ger", "it", "ita", "pt", "por", "nl", "nld", "dut",
        "tr", "tur", "vi", "vie", "pl", "pol", "ro", "ron", "rum",
        "sv", "swe", "no", "nor", "nob", "nno", "da", "dan", "fi", "fin",
        "cs", "ces", "cze", "hu", "hun", "tl", "tgl", "fil",
    )

    private val latinUnicodeBlocks = setOf(
        Character.UnicodeBlock.BASIC_LATIN,
        Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
        Character.UnicodeBlock.LATIN_EXTENDED_A,
        Character.UnicodeBlock.LATIN_EXTENDED_B,
        Character.UnicodeBlock.LATIN_EXTENDED_ADDITIONAL,
    )

    private const val MIN_DIALOGUE_VIDEO_DURATION_MS = 10 * 60_000L
    private const val MIN_DIALOGUE_CUES_FOR_LONG_VIDEO = 10
    private const val MIN_RANGE_CHECK_DURATION_MS = 15 * 60_000L
    private const val OUT_OF_RANGE_GRACE_MS = 60_000L
    private const val MIN_END_COVERAGE_RATIO = 0.20
    private const val MAX_OUT_OF_RANGE_RATIO = 0.80
    private const val SAMPLE_CUES_FOR_SCRIPT = 60
    private const val MIN_CHARS_FOR_GARBLED_CHECK = 40
    private const val MAX_GARBLED_RATIO = 0.25
    private const val MIN_LETTERS_FOR_SCRIPT_CHECK = 30
    private const val MIN_LATIN_LETTER_RATIO = 0.40

    fun validate(
        cues: List<SubtitleCueSample>,
        videoDurationMs: Long,
        targetLanguage: String,
    ): SubtitleRejectReason {
        val meaningful = ArrayList<SubtitleCueSample>(cues.size)
        for (cue in cues) {
            val cleaned = stripMarkup(cue.text)
            if (cleaned.isEmpty()) continue
            if (isWatermarkOrAd(cleaned)) continue
            meaningful.add(cue.copy(text = cleaned))
        }

        if (meaningful.isEmpty()) return SubtitleRejectReason.EMPTY

        if (videoDurationMs > MIN_DIALOGUE_VIDEO_DURATION_MS &&
            meaningful.size < MIN_DIALOGUE_CUES_FOR_LONG_VIDEO
        ) {
            return SubtitleRejectReason.TOO_FEW_DIALOGUE_CUES
        }

        if (videoDurationMs > MIN_RANGE_CHECK_DURATION_MS &&
            meaningful.size >= MIN_DIALOGUE_CUES_FOR_LONG_VIDEO
        ) {
            val lastCueStartMs = meaningful.maxOf { it.startMs }
            if (lastCueStartMs < (videoDurationMs * MIN_END_COVERAGE_RATIO).toLong()) {
                return SubtitleRejectReason.TRUNCATED_OR_OUT_OF_RANGE
            }
            val limitMs = videoDurationMs + OUT_OF_RANGE_GRACE_MS
            val outOfRangeCount = meaningful.count { it.startMs > limitMs }
            if (outOfRangeCount.toDouble() / meaningful.size > MAX_OUT_OF_RANGE_RATIO) {
                return SubtitleRejectReason.TRUNCATED_OR_OUT_OF_RANGE
            }
        }

        val joined = meaningful
            .take(SAMPLE_CUES_FOR_SCRIPT)
            .joinToString(" ") { it.text }
        val nonWsLength = joined.count { !it.isWhitespace() }
        if (nonWsLength >= MIN_CHARS_FOR_GARBLED_CHECK) {
            val replacementCount = joined.count { it == '\uFFFD' }
            val questionRunCount = repeatedQuestionRegex.findAll(joined).sumOf { it.value.length }
            if ((replacementCount + questionRunCount).toDouble() / nonWsLength > MAX_GARBLED_RATIO) {
                return SubtitleRejectReason.GARBLED_OR_WRONG_SCRIPT
            }

            val baseLang = targetLanguage
                .trim()
                .lowercase(Locale.ROOT)
                .substringBefore('-')
                .substringBefore('_')
            if (baseLang in latinBaseLanguages) {
                var totalLetters = 0
                var latinLetters = 0
                for (ch in joined) {
                    if (!Character.isLetter(ch)) continue
                    totalLetters++
                    if (ch in 'A'..'Z' || ch in 'a'..'z' || Character.UnicodeBlock.of(ch) in latinUnicodeBlocks) {
                        latinLetters++
                    }
                }
                if (totalLetters >= MIN_LETTERS_FOR_SCRIPT_CHECK &&
                    latinLetters.toDouble() / totalLetters < MIN_LATIN_LETTER_RATIO
                ) {
                    return SubtitleRejectReason.GARBLED_OR_WRONG_SCRIPT
                }
            }
        }

        return SubtitleRejectReason.OK
    }

    private fun stripMarkup(text: String): String =
        markupTagRegex.replace(text, " ").trim()

    private fun isWatermarkOrAd(cleanedText: String): Boolean {
        val lower = cleanedText.lowercase(Locale.ROOT)
        return watermarkKeywords.any { lower.contains(it) }
    }
}
