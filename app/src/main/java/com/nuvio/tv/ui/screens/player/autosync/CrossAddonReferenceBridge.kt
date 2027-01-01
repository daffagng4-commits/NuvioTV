package com.nuvio.tv.ui.screens.player.autosync

import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.PlayerSubtitleCueParser
import com.nuvio.tv.ui.screens.player.SubtitleCueSample
import com.nuvio.tv.ui.screens.player.SubtitleQualityValidator
import com.nuvio.tv.ui.screens.player.SubtitleRejectReason
import com.nuvio.tv.ui.screens.player.SubtitleSyncCue
import com.nuvio.tv.ui.screens.player.SubtitleTrackHeuristics
import com.nuvio.tv.ui.screens.player.computeReleaseMatchScore
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

internal data class CrossAddonBridgeCandidate(
    val subtitle: Subtitle,
    val confidenceScore: Int,
    val normalizedLang: String,
)

internal data class CrossAddonBridgeResult(
    val timeline: AutoSyncTimelineRetimeResult,
    val referenceSubtitle: Subtitle,
    val referenceLanguage: String,
)

/**
 * Tier 3 AutoSync waterfall: when embedded container subtitle references (Tier 1 & 2) are absent
 * or unreadable, attempts to align the target subtitle (e.g. Indonesian) against a STRICTLY
 * high-confidence external reference subtitle (preferring English) matching the stream release.
 * Never picks an arbitrary first English subtitle.
 */
internal object CrossAddonReferenceBridge {
    const val HIGH_CONFIDENCE_MIN_SCORE = 4
    const val VIDEO_HASH_MATCH_BONUS = 6
    const val MAX_BRIDGE_CANDIDATES = 2
    const val MIN_BRIDGE_CUES = 20
    const val STRICT_MIN_TARGET_COVERAGE = 0.85
    const val STRICT_MAX_AVG_GROUP_COST = 2.0
    const val STRICT_MIN_SCALE = 0.94
    const val STRICT_MAX_SCALE = 1.06

    private val NON_RETIMABLE_EXTENSIONS = setOf("ttml", "xml", "dfxp", "smi", "idx", "sub")

    fun normalizeBaseLanguage(lang: String?): String =
        lang.orEmpty()
            .trim()
            .lowercase(Locale.ROOT)
            .substringBefore('-')
            .substringBefore('_')

    fun selectReferenceCandidates(
        targetSubtitle: Subtitle,
        allAddonSubtitles: List<Subtitle>,
        streamHint: String?,
        streamVideoHash: String? = null,
    ): List<CrossAddonBridgeCandidate> {
        val targetBaseLang = normalizeBaseLanguage(targetSubtitle.lang)
        val indexed = ArrayList<Pair<Int, CrossAddonBridgeCandidate>>()
        allAddonSubtitles.forEachIndexed { index, sub ->
            if (sub.url == targetSubtitle.url || sub.url.isBlank()) return@forEachIndexed
            val baseLang = normalizeBaseLanguage(sub.lang)
            if (baseLang.isBlank() || baseLang == targetBaseLang) return@forEachIndexed
            if (!isRetimableFormat(sub.url)) return@forEachIndexed
            if (SubtitleTrackHeuristics.isNonDialogueAddonSubtitle(sub)) return@forEachIndexed

            val score = computeReleaseMatchScore(sub, streamHint) +
                if (matchesVideoHash(sub, streamVideoHash)) VIDEO_HASH_MATCH_BONUS else 0
            if (score < HIGH_CONFIDENCE_MIN_SCORE) return@forEachIndexed

            indexed += index to CrossAddonBridgeCandidate(
                subtitle = sub,
                confidenceScore = score,
                normalizedLang = baseLang,
            )
        }
        return indexed
            .sortedWith(
                compareByDescending<Pair<Int, CrossAddonBridgeCandidate>> { (_, cand) ->
                    if (targetBaseLang != "en" && cand.normalizedLang == "en") 1 else 0
                }
                    .thenByDescending { (_, cand) -> cand.confidenceScore }
                    .thenBy { (idx, _) -> idx },
            )
            .map { it.second }
            .distinctBy { it.subtitle.url }
            .take(MAX_BRIDGE_CANDIDATES)
    }

    fun alignCues(
        referenceCues: List<SubtitleSyncCue>,
        targetCues: List<SubtitleSyncCue>,
        referenceLanguage: String,
    ): AutoSyncTimelineRetimeResult? {
        if (referenceCues.size < MIN_BRIDGE_CUES || targetCues.size < MIN_BRIDGE_CUES) {
            return null
        }
        val result = AutoSyncTimelineRetimer.retime(
            reference = referenceCues,
            target = targetCues,
            coarseScale = 1.0,
            coarseInterceptMs = 0.0,
            discoverAlignment = true,
            allowAmbiguousDelayOnlyMargin = false,
        ) ?: return null
        val accepted = result.confident &&
            result.targetCoverage >= STRICT_MIN_TARGET_COVERAGE &&
            result.averageGroupCost <= STRICT_MAX_AVG_GROUP_COST &&
            result.alignmentScale in STRICT_MIN_SCALE..STRICT_MAX_SCALE
        if (!accepted) return null
        return result.copy(
            alignmentSource = "cross-addon-bridge:${referenceLanguage.uppercase(Locale.ROOT)}",
        )
    }

    suspend fun tryResolve(
        targetSubtitle: Subtitle,
        targetBody: String,
        allAddonSubtitles: List<Subtitle>,
        streamHint: String?,
        videoDurationMs: Long,
        streamVideoHash: String? = null,
    ): CrossAddonBridgeResult? {
        val candidates = selectReferenceCandidates(
            targetSubtitle = targetSubtitle,
            allAddonSubtitles = allAddonSubtitles,
            streamHint = streamHint,
            streamVideoHash = streamVideoHash,
        )
        if (candidates.isEmpty()) return null

        val targetCues = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
            PlayerSubtitleCueParser.parseFromText(targetBody, targetSubtitle.url)
        }
        if (targetCues.size < MIN_BRIDGE_CUES) return null

        for (candidate in candidates) {
            val refBody = try {
                AutomaticSubtitleSync.downloadSubtitleBody(
                    url = candidate.subtitle.url,
                    headers = candidate.subtitle.headers.orEmpty(),
                    languageHint = candidate.subtitle.lang,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                continue
            }

            val refCues = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                PlayerSubtitleCueParser.parseFromText(refBody, candidate.subtitle.url)
            }
            if (refCues.size < MIN_BRIDGE_CUES) continue

            val quality = SubtitleQualityValidator.validate(
                cues = refCues.map { SubtitleCueSample(it.startTimeMs, it.endTimeMs, it.text) },
                videoDurationMs = videoDurationMs,
                targetLanguage = candidate.subtitle.lang,
            )
            if (quality != SubtitleRejectReason.OK) continue

            val aligned = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
                alignCues(
                    referenceCues = refCues,
                    targetCues = targetCues,
                    referenceLanguage = candidate.normalizedLang,
                )
            } ?: continue

            return CrossAddonBridgeResult(
                timeline = aligned,
                referenceSubtitle = candidate.subtitle,
                referenceLanguage = candidate.normalizedLang,
            )
        }
        return null
    }

    private fun isRetimableFormat(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
        val ext = path.substringAfterLast('/').substringAfterLast('.', missingDelimiterValue = "")
        return ext !in NON_RETIMABLE_EXTENSIONS
    }

    private fun matchesVideoHash(subtitle: Subtitle, streamVideoHash: String?): Boolean {
        val hash = streamVideoHash?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.length >= 8 }
            ?: return false
        return subtitle.id.lowercase(Locale.ROOT).contains(hash) ||
            subtitle.url.lowercase(Locale.ROOT).contains(hash)
    }
}
