package com.nuvio.tv.ui.screens.stream

import androidx.compose.runtime.Immutable
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import java.util.Locale
import kotlin.math.roundToInt

@Immutable
data class DeviceCapabilityProfile(
    val maxDisplayHeight: Int = 1080,
    val supportsHdr10: Boolean = false,
    val supportsDolbyVision: Boolean = false,
    val hasHwAv1: Boolean = false,
    val hasHwHevc10Bit: Boolean = true,
    val hasHwH264: Boolean = true,
    val maxHwVideoHeight: Int = 1080,
    val maxHwBitrateMbps: Double? = null,
    val isLowRamTier: Boolean = false,
    val dvConversionEnabled: Boolean = false,
) {
    val effectiveMaxHeight: Int
        get() = maxOf(minOf(maxDisplayHeight, maxHwVideoHeight), 480)
}

enum class SmoothTier(val rank: Int) {
    RECOMMENDED(0),
    SUBOPTIMAL(1),
    NOT_RECOMMENDED(2),
}

@Immutable
data class StreamSmoothAssessment(
    val tier: SmoothTier,
    val badgeLabel: String,
    val reason: String? = null,
    val effectiveBitrateMbps: Double? = null,
    val isBitrateUnknown: Boolean = false,
)

data class RankedAddonStreams(
    val streams: List<Stream>,
    val assessments: Map<String, StreamSmoothAssessment>,
)

internal object SmartSmoothStreamRanker {
    private val DIRECT_MBPS_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*Mbps""", RegexOption.IGNORE_CASE)
    private val SIZE_UNIT_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(GB|GiB|MB|MiB)""", RegexOption.IGNORE_CASE)
    private val DURATION_HMS_COLON_REGEX = Regex("""(\d+)\s*h\s*[: ]?\s*(\d+)\s*m(?:\s*[: ]?\s*(\d+)\s*s)?""", RegexOption.IGNORE_CASE)
    private val DURATION_MS_COLON_REGEX = Regex("""(\d+)\s*m\s*[: ]?\s*(\d+)\s*s""", RegexOption.IGNORE_CASE)
    private val DURATION_MIN_ONLY_REGEX = Regex("""\b(\d{1,3})\s*(?:min|mins|minutes)\b""", RegexOption.IGNORE_CASE)

    private val CAM_TS_REGEX = Regex("""\b(?:hdcam|camrip|cam|telesync|hdts|ts|telecine|tc|screener|scr)\b""", RegexOption.IGNORE_CASE)
    private val AV1_REGEX = Regex("""\b(?:av1|av01)\b""", RegexOption.IGNORE_CASE)
    private val HEVC_REGEX = Regex("""\b(?:hevc|x265|h\.?265)\b""", RegexOption.IGNORE_CASE)
    private val TEN_BIT_REGEX = Regex("""\b(?:10[\s-]?bit|hi10p?|main10)\b""", RegexOption.IGNORE_CASE)
    private val DV_REGEX = Regex("""\b(?:dv|dovi|dolby[\s._-]*vision)\b""", RegexOption.IGNORE_CASE)
    private val DV7_REGEX = Regex("""\b(?:dv7|dv[\s._-]*p7|profile[\s._-]*7|fel|mel)\b""", RegexOption.IGNORE_CASE)
    private val HDR10_REGEX = Regex("""\b(?:hdr10\+?|hdr)\b""", RegexOption.IGNORE_CASE)

    private val REMUX_REGEX = Regex("""\bremux\b""", RegexOption.IGNORE_CASE)
    private val BLURAY_REGEX = Regex("""\b(?:blu[\s._-]?ray|bdrip|brrip)\b""", RegexOption.IGNORE_CASE)
    private val WEBDL_REGEX = Regex("""\bweb[\s._-]?dl\b""", RegexOption.IGNORE_CASE)
    private val WEBRIP_REGEX = Regex("""\bweb[\s._-]?rip\b""", RegexOption.IGNORE_CASE)
    private val HDTV_REGEX = Regex("""\bhdtv\b""", RegexOption.IGNORE_CASE)

    private val RES_2160_REGEX = Regex("""\b(?:2160p|4k|uhd)\b""", RegexOption.IGNORE_CASE)
    private val RES_1080_REGEX = Regex("""\b1080p\b""", RegexOption.IGNORE_CASE)
    private val RES_720_REGEX = Regex("""\b720p\b""", RegexOption.IGNORE_CASE)
    private val RES_480_REGEX = Regex("""\b(?:480p|sd)\b""", RegexOption.IGNORE_CASE)

    fun assessmentKey(stream: Stream): String = stream.stableKey(0)

    fun isNonVideoCard(stream: Stream): Boolean =
        stream.url.isNullOrBlank() &&
            stream.infoHash.isNullOrBlank() &&
            stream.externalUrl.isNullOrBlank() &&
            stream.ytId.isNullOrBlank() &&
            stream.serverTarget == null &&
            stream.clientResolve?.infoHash.isNullOrBlank()

    fun isVideoAddon(streams: List<Stream>): Boolean =
        streams.any { !isNonVideoCard(it) }

    fun safeBitrateLimitMbps(
        measuredSpeedMbps: Double,
        isLowRamTier: Boolean,
    ): Double {
        val factor = if (isLowRamTier) 1.8 else 1.5
        return (measuredSpeedMbps / factor).coerceAtLeast(0.0)
    }

    fun rankAddonStreams(
        streams: List<Stream>,
        device: DeviceCapabilityProfile,
        measuredSpeedMbps: Double?,
        fallbackRuntimeMinutes: Int? = null,
    ): RankedAddonStreams {
        if (streams.isEmpty() || !isVideoAddon(streams)) {
            return RankedAddonStreams(streams = streams, assessments = emptyMap())
        }

        val safeSpeedLimit = measuredSpeedMbps?.takeIf { it > 0.0 }?.let {
            safeBitrateLimitMbps(it, device.isLowRamTier)
        }

        data class ScoredStream(
            val originalIndex: Int,
            val stream: Stream,
            val tier: SmoothTier,
            val reason: String?,
            val isCached: Boolean,
            val resolution: Int,
            val sourceQualityRank: Int,
            val prefersNativeHdr: Boolean,
            val effectiveBitrateMbps: Double?,
            val isBitrateUnknown: Boolean,
        )

        val scored = streams.mapIndexed { index, stream ->
            if (isNonVideoCard(stream)) {
                return@mapIndexed ScoredStream(
                    originalIndex = index,
                    stream = stream,
                    tier = SmoothTier.NOT_RECOMMENDED,
                    reason = null,
                    isCached = false,
                    resolution = 0,
                    sourceQualityRank = 0,
                    prefersNativeHdr = false,
                    effectiveBitrateMbps = null,
                    isBitrateUnknown = true,
                )
            }

            val text = combinedText(stream)
            val parsed = stream.clientResolve?.stream?.raw?.parsed
            val resolution = detectResolution(text, stream.quality, stream.qualityValue, parsed?.resolution)
            val isCached = detectCached(stream, text)
            val bitrate = extractBitrateMbps(stream, text, fallbackRuntimeMinutes)
            val isBitrateUnknown = bitrate == null
            val hasDv = DV_REGEX.containsMatchIn(text) || parsed?.hdr.orEmpty().any { DV_REGEX.containsMatchIn(it) }
            val hasDv7 = DV7_REGEX.containsMatchIn(text)
            val hasHdr10 = HDR10_REGEX.containsMatchIn(text) || parsed?.hdr.orEmpty().any { HDR10_REGEX.containsMatchIn(it) }
            val hasAv1 = AV1_REGEX.containsMatchIn(text) || parsed?.codec?.let { AV1_REGEX.containsMatchIn(it) } == true
            val hasHevc10 = (HEVC_REGEX.containsMatchIn(text) || parsed?.codec?.let { HEVC_REGEX.containsMatchIn(it) } == true) &&
                (TEN_BIT_REGEX.containsMatchIn(text) || parsed?.bitDepth?.contains("10") == true || hasHdr10 || hasDv)

            val redReason = when {
                CAM_TS_REGEX.containsMatchIn(text) -> "CAM/TS"
                hasAv1 && !device.hasHwAv1 -> "No HW AV1"
                hasHevc10 && !device.hasHwHevc10Bit -> "No HW HEVC 10-bit"
                resolution >= 2160 && device.effectiveMaxHeight < 2160 -> "TV max ${device.effectiveMaxHeight}p"
                hasDv && !hasHdr10 && !device.supportsDolbyVision && !device.dvConversionEnabled -> "DV tanpa HDR10"
                bitrate != null && device.maxHwBitrateMbps != null && bitrate > device.maxHwBitrateMbps ->
                    "${formatMbps(bitrate)} Mbps > HW ${formatMbps(device.maxHwBitrateMbps)} Mbps"
                bitrate != null && safeSpeedLimit != null && bitrate > safeSpeedLimit ->
                    "${formatMbps(bitrate)} Mbps > batas ${formatMbps(safeSpeedLimit)} Mbps"
                else -> null
            }

            val yellowReason = when {
                redReason != null -> null
                !isCached -> "Uncached"
                isBitrateUnknown -> "Bitrate tidak diketahui"
                else -> null
            }

            val tier = when {
                redReason != null -> SmoothTier.NOT_RECOMMENDED
                yellowReason != null -> SmoothTier.SUBOPTIMAL
                else -> SmoothTier.RECOMMENDED
            }

            ScoredStream(
                originalIndex = index,
                stream = stream,
                tier = tier,
                reason = redReason ?: yellowReason,
                isCached = isCached,
                resolution = resolution,
                sourceQualityRank = detectSourceQualityRank(text),
                prefersNativeHdr = (hasHdr10 && device.supportsHdr10 && !hasDv7) || (hasDv && device.supportsDolbyVision && !hasDv7),
                effectiveBitrateMbps = bitrate,
                isBitrateUnknown = isBitrateUnknown,
            )
        }

        val sorted = scored.sortedWith(
            compareBy<ScoredStream> { it.tier.rank }
                .thenByDescending { it.isCached }
                .thenByDescending { if (it.resolution <= device.effectiveMaxHeight) it.resolution else 0 }
                .thenByDescending { it.sourceQualityRank }
                .thenByDescending { it.prefersNativeHdr }
                .thenByDescending { it.effectiveBitrateMbps ?: -1.0 }
                .thenBy { it.originalIndex }
        )

        var sawTopRecommended = false
        val assessments = LinkedHashMap<String, StreamSmoothAssessment>(sorted.size)
        for (entry in sorted) {
            if (isNonVideoCard(entry.stream)) continue
            val badgeLabel = when (entry.tier) {
                SmoothTier.RECOMMENDED -> {
                    if (!sawTopRecommended) {
                        sawTopRecommended = true
                        "✓ Rekomendasi"
                    } else {
                        "✓ Lancar"
                    }
                }
                SmoothTier.SUBOPTIMAL -> "⚠ Kurang Optimal"
                SmoothTier.NOT_RECOMMENDED -> "✕ Tidak Direkomendasikan"
            }
            assessments[assessmentKey(entry.stream)] = StreamSmoothAssessment(
                tier = entry.tier,
                badgeLabel = badgeLabel,
                reason = entry.reason,
                effectiveBitrateMbps = entry.effectiveBitrateMbps,
                isBitrateUnknown = entry.isBitrateUnknown,
            )
        }

        return RankedAddonStreams(
            streams = sorted.map { it.stream },
            assessments = assessments,
        )
    }

    internal fun extractBitrateMbps(
        stream: Stream,
        combinedText: String = SmartSmoothStreamRanker.combinedText(stream),
        fallbackRuntimeMinutes: Int? = null,
    ): Double? {
        // Layer 1: direct XX.X Mbps text
        DIRECT_MBPS_REGEX.find(combinedText)?.groupValues?.getOrNull(1)
            ?.replace(',', '.')
            ?.toDoubleOrNull()
            ?.takeIf { it > 0.0 && it < 500.0 }
            ?.let { return it }

        // Layer 2: episode size (first size before '/') / duration * 8192
        val sizeGb = extractEpisodeSizeGb(stream, combinedText) ?: return null
        val durationMinutes = extractDurationMinutes(stream, combinedText, fallbackRuntimeMinutes) ?: return null
        if (durationMinutes <= 0.0) return null
        val durationSeconds = durationMinutes * 60.0
        val mbps = (sizeGb * 8192.0) / durationSeconds
        return mbps.takeIf { it.isFinite() && it > 0.0 }
    }

    internal fun extractEpisodeSizeGb(
        stream: Stream,
        combinedText: String = SmartSmoothStreamRanker.combinedText(stream),
    ): Double? {
        stream.behaviorHints?.videoSize?.takeIf { it > 0L }?.let { bytes ->
            return bytes / (1024.0 * 1024.0 * 1024.0)
        }
        stream.clientResolve?.stream?.raw?.size?.takeIf { it > 0L }?.let { bytes ->
            return bytes / (1024.0 * 1024.0 * 1024.0)
        }
        // Take the FIRST size occurrence (handles "4.49 GB / 294 GB" episode/pack format).
        val match = SIZE_UNIT_REGEX.find(combinedText) ?: return null
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        if (value <= 0.0) return null
        return when (match.groupValues[2].lowercase(Locale.US)) {
            "gb", "gib" -> value
            "mb", "mib" -> value / 1024.0
            else -> null
        }
    }

    internal fun extractDurationMinutes(
        stream: Stream,
        combinedText: String = SmartSmoothStreamRanker.combinedText(stream),
        fallbackRuntimeMinutes: Int? = null,
    ): Double? {
        stream.clientResolve?.stream?.raw?.parsed?.duration?.takeIf { it > 0L }?.let { raw ->
            return if (raw > 10_000L) raw / 60_000.0 else raw / 60.0
        }
        DURATION_HMS_COLON_REGEX.find(combinedText)?.let { m ->
            val h = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val min = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val sec = m.groupValues.getOrNull(3)?.toDoubleOrNull() ?: 0.0
            val total = h * 60.0 + min + sec / 60.0
            if (total > 0.0) return total
        }
        DURATION_MS_COLON_REGEX.find(combinedText)?.let { m ->
            val min = m.groupValues[1].toDoubleOrNull() ?: 0.0
            val sec = m.groupValues[2].toDoubleOrNull() ?: 0.0
            val total = min + sec / 60.0
            if (total > 0.0) return total
        }
        DURATION_MIN_ONLY_REGEX.find(combinedText)?.let { m ->
            val min = m.groupValues[1].toDoubleOrNull()
            if (min != null && min > 0.0) return min
        }
        return fallbackRuntimeMinutes?.takeIf { it > 0 }?.toDouble()
    }

    private fun combinedText(stream: Stream): String = buildString {
        stream.name?.let { append(it).append(' ') }
        stream.title?.let { append(it).append(' ') }
        stream.description?.let { append(it).append(' ') }
        stream.behaviorHints?.filename?.let { append(it).append(' ') }
        stream.clientResolve?.stream?.raw?.filename?.let { append(it).append(' ') }
    }

    private fun detectCached(stream: Stream, text: String): Boolean {
        if (stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED) return true
        if (stream.clientResolve?.isCached == true) return true
        if (text.contains("⚡") || text.contains("[TB+]", ignoreCase = true) ||
            text.contains("[RD+]", ignoreCase = true) || text.contains("[AD+]", ignoreCase = true) ||
            text.contains("Ready", ignoreCase = true) || text.contains("Cached", ignoreCase = true)
        ) {
            return true
        }
        return !stream.getStreamUrl().isNullOrBlank() && !stream.isTorrent()
    }

    internal fun detectExplicitResolution(stream: Stream): Int? {
        val text = combinedText(stream)
        val parsedRes = stream.clientResolve?.stream?.raw?.parsed?.resolution
        val probe = "${parsedRes.orEmpty()} ${stream.quality.orEmpty()} $text"
        return when {
            stream.qualityValue >= 2160 || RES_2160_REGEX.containsMatchIn(probe) -> 2160
            stream.qualityValue >= 1080 || RES_1080_REGEX.containsMatchIn(probe) -> 1080
            stream.qualityValue >= 720 || RES_720_REGEX.containsMatchIn(probe) -> 720
            stream.qualityValue >= 480 || RES_480_REGEX.containsMatchIn(probe) -> 480
            else -> null
        }
    }

    private fun detectResolution(
        text: String,
        quality: String?,
        qualityValue: Int,
        parsedResolution: String?,
    ): Int {
        val probe = "${parsedResolution.orEmpty()} ${quality.orEmpty()} $text"
        return when {
            qualityValue >= 2160 || RES_2160_REGEX.containsMatchIn(probe) -> 2160
            qualityValue >= 1080 || RES_1080_REGEX.containsMatchIn(probe) -> 1080
            qualityValue >= 720 || RES_720_REGEX.containsMatchIn(probe) -> 720
            qualityValue >= 480 || RES_480_REGEX.containsMatchIn(probe) -> 480
            else -> 1080
        }
    }

    private fun detectSourceQualityRank(text: String): Int = when {
        REMUX_REGEX.containsMatchIn(text) -> 5
        BLURAY_REGEX.containsMatchIn(text) -> 4
        WEBDL_REGEX.containsMatchIn(text) -> 3
        WEBRIP_REGEX.containsMatchIn(text) -> 2
        HDTV_REGEX.containsMatchIn(text) -> 1
        else -> 0
    }

    private fun formatMbps(value: Double): String {
        val rounded = (value * 10.0).roundToInt() / 10.0
        return if (rounded % 1.0 == 0.0) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }
}
