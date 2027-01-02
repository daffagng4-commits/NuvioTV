package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import java.util.Locale

internal const val EASY_MODE_SOFT_CAP_MBPS = 20.0

internal enum class EasyModeClass(val priority: Int) {
    CLASS_A_SAFE_HTTP(0),
    CLASS_B_UNKNOWN_HTTP(1),
    CLASS_C_HIGH_BITRATE_FALLBACK(2),
    CLASS_D_P2P_TORRENT(3),
}

internal data class EasyModeRankedCandidate(
    val stream: Stream,
    val streamClass: EasyModeClass,
    val resolution: Int,
    val effectiveBitrateMbps: Double?,
    val sourceQualityRank: Int,
    val isHls: Boolean,
    val originalIndex: Int,
    val isSafetyNetFallback: Boolean = false,
    val isForeignDubOnly: Boolean = false,
)

/**
 * Addon-agnostic 4-class stream ranker for Mode Ramah Awam (Easy Mode).
 * Never inspects addon names; relies strictly on protocol fields, universal text
 * signals, hardware capabilities, and the session blacklist.
 */
internal object EasyModeStreamRanker {
    private val UNCACHED_TEXT_REGEX = Regex("""\b(?:not[\s_-]*cached|uncached)\b""", RegexOption.IGNORE_CASE)
    private val DOWNLOAD_TEXT_REGEX = Regex("""\bdownload(?:ing)?\b""", RegexOption.IGNORE_CASE)

    private val CAM_TS_REGEX = Regex("""\b(?:hdcam|camrip|cam|telesync|hdts|ts|telecine|tc|screener|scr)\b""", RegexOption.IGNORE_CASE)
    private val AV1_REGEX = Regex("""\b(?:av1|av01)\b""", RegexOption.IGNORE_CASE)
    private val HEVC_REGEX = Regex("""\b(?:hevc|x265|h\.?265)\b""", RegexOption.IGNORE_CASE)
    private val TEN_BIT_REGEX = Regex("""\b(?:10[\s-]?bit|hi10p?|main10)\b""", RegexOption.IGNORE_CASE)
    private val DV_REGEX = Regex("""\b(?:dv|dovi|dolby[\s._-]*vision)\b""", RegexOption.IGNORE_CASE)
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
    private val FOREIGN_DUB_REGEX = Regex(
        """\b(?:rus|russian|hin|hindi|ita|italian|spa|spanish|latino|castellano|fre|french|ger|german|deu|pol|polish|por|portuguese|dublado|tur|turkish|ara|arabic|ukr|ukrainian|dub|dubbed)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MULTI_OR_ENGLISH_REGEX = Regex(
        """\b(?:multi|dual[\s._-]*audio|dual|eng|english|original|orig|vostfr|subbed)\b""",
        RegexOption.IGNORE_CASE,
    )

    internal fun isForeignDubOnly(text: String): Boolean =
        FOREIGN_DUB_REGEX.containsMatchIn(text) && !MULTI_OR_ENGLISH_REGEX.containsMatchIn(text)

    fun rank(
        streams: List<Stream>,
        device: DeviceCapabilityProfile,
        fallbackRuntimeMinutes: Int? = null,
        blacklist: SessionBadStreamBlacklistStore = SessionBadStreamBlacklist.store,
        softCapMbps: Double = EASY_MODE_SOFT_CAP_MBPS,
    ): List<EasyModeRankedCandidate> {
        if (streams.isEmpty()) return emptyList()

        val accepted = ArrayList<EasyModeRankedCandidate>(streams.size)
        for (index in streams.indices) {
            val stream = streams[index]
            if (!isPlayableTarget(stream)) continue
            if (blacklist.isBlacklisted(stream)) continue

            val text = cardText(stream)
            if (isUncached(stream, text)) continue
            if (CAM_TS_REGEX.containsMatchIn(text)) continue

            val parsed = stream.clientResolve?.stream?.raw?.parsed
            val hasDv = DV_REGEX.containsMatchIn(text) || parsed?.hdr.orEmpty().any { DV_REGEX.containsMatchIn(it) }
            val hasHdr10 = HDR10_REGEX.containsMatchIn(text) || parsed?.hdr.orEmpty().any { HDR10_REGEX.containsMatchIn(it) }
            val hasAv1 = AV1_REGEX.containsMatchIn(text) || parsed?.codec?.let { AV1_REGEX.containsMatchIn(it) } == true
            val hasHevc10 = (HEVC_REGEX.containsMatchIn(text) || parsed?.codec?.let { HEVC_REGEX.containsMatchIn(it) } == true) &&
                (TEN_BIT_REGEX.containsMatchIn(text) || parsed?.bitDepth?.contains("10") == true || hasHdr10 || hasDv)

            if (hasAv1 && !device.hasHwAv1) continue
            if (hasHevc10 && !device.hasHwHevc10Bit) continue
            if (hasDv && !hasHdr10 && !device.supportsDolbyVision && !device.dvConversionEnabled) continue

            val bitrate = SmartSmoothStreamRanker.extractBitrateMbps(
                stream = stream,
                combinedText = text,
                fallbackRuntimeMinutes = fallbackRuntimeMinutes,
            )
            if (bitrate != null && device.maxHwBitrateMbps != null && bitrate > device.maxHwBitrateMbps) {
                continue
            }

            val streamClass = when {
                stream.isTorrent() -> EasyModeClass.CLASS_D_P2P_TORRENT
                bitrate == null -> EasyModeClass.CLASS_B_UNKNOWN_HTTP
                bitrate <= softCapMbps -> EasyModeClass.CLASS_A_SAFE_HTTP
                else -> EasyModeClass.CLASS_C_HIGH_BITRATE_FALLBACK
            }

            val resolution = detectResolution(
                text = text,
                quality = stream.quality,
                qualityValue = stream.qualityValue,
                parsedResolution = parsed?.resolution,
            )
            accepted.add(
                EasyModeRankedCandidate(
                    stream = stream,
                    streamClass = streamClass,
                    resolution = resolution,
                    effectiveBitrateMbps = bitrate,
                    sourceQualityRank = detectSourceQualityRank(text),
                    isHls = isHlsUrl(stream.getStreamUrl()),
                    originalIndex = index,
                    isForeignDubOnly = isForeignDubOnly(text),
                )
            )
        }

        val maxDisplayHeight = device.effectiveMaxHeight
        if (accepted.isEmpty()) {
            return buildSafetyNetFallback(
                streams = streams,
                blacklist = blacklist,
                fallbackRuntimeMinutes = fallbackRuntimeMinutes,
                softCapMbps = softCapMbps,
                maxDisplayHeight = maxDisplayHeight,
            )
        }
        return accepted.sortedWith(
            Comparator { a, b ->
                val classCmp = a.streamClass.priority.compareTo(b.streamClass.priority)
                if (classCmp != 0) return@Comparator classCmp

                val dubCmp = a.isForeignDubOnly.compareTo(b.isForeignDubOnly)
                if (dubCmp != 0) return@Comparator dubCmp

                val aFits = if (a.resolution in 1..maxDisplayHeight) 1 else 0
                val bFits = if (b.resolution in 1..maxDisplayHeight) 1 else 0

                when (a.streamClass) {
                    EasyModeClass.CLASS_A_SAFE_HTTP -> {
                        val fitCmp = bFits.compareTo(aFits)
                        if (fitCmp != 0) return@Comparator fitCmp
                        val resCmp = b.resolution.compareTo(a.resolution)
                        if (resCmp != 0) return@Comparator resCmp
                        val srcCmp = b.sourceQualityRank.compareTo(a.sourceQualityRank)
                        if (srcCmp != 0) return@Comparator srcCmp
                        val brCmp = (b.effectiveBitrateMbps ?: -1.0).compareTo(a.effectiveBitrateMbps ?: -1.0)
                        if (brCmp != 0) return@Comparator brCmp
                        a.originalIndex.compareTo(b.originalIndex)
                    }
                    EasyModeClass.CLASS_B_UNKNOWN_HTTP,
                    EasyModeClass.CLASS_D_P2P_TORRENT -> {
                        val fitCmp = bFits.compareTo(aFits)
                        if (fitCmp != 0) return@Comparator fitCmp
                        val resCmp = b.resolution.compareTo(a.resolution)
                        if (resCmp != 0) return@Comparator resCmp
                        val srcCmp = b.sourceQualityRank.compareTo(a.sourceQualityRank)
                        if (srcCmp != 0) return@Comparator srcCmp
                        a.originalIndex.compareTo(b.originalIndex)
                    }
                    EasyModeClass.CLASS_C_HIGH_BITRATE_FALLBACK -> {
                        val brCmp = (a.effectiveBitrateMbps ?: Double.MAX_VALUE)
                            .compareTo(b.effectiveBitrateMbps ?: Double.MAX_VALUE)
                        if (brCmp != 0) return@Comparator brCmp
                        val fitCmp = bFits.compareTo(aFits)
                        if (fitCmp != 0) return@Comparator fitCmp
                        val resCmp = b.resolution.compareTo(a.resolution)
                        if (resCmp != 0) return@Comparator resCmp
                        a.originalIndex.compareTo(b.originalIndex)
                    }
                }
            }
        )
    }

    fun rankStreams(
        streams: List<Stream>,
        device: DeviceCapabilityProfile,
        fallbackRuntimeMinutes: Int? = null,
        blacklist: SessionBadStreamBlacklistStore = SessionBadStreamBlacklist.store,
        softCapMbps: Double = EASY_MODE_SOFT_CAP_MBPS,
    ): List<Stream> = rank(
        streams = streams,
        device = device,
        fallbackRuntimeMinutes = fallbackRuntimeMinutes,
        blacklist = blacklist,
        softCapMbps = softCapMbps,
    ).map { it.stream }

    fun hasClassACandidate(
        streams: List<Stream>,
        device: DeviceCapabilityProfile,
        fallbackRuntimeMinutes: Int? = null,
        blacklist: SessionBadStreamBlacklistStore = SessionBadStreamBlacklist.store,
        softCapMbps: Double = EASY_MODE_SOFT_CAP_MBPS,
    ): Boolean = rank(
        streams = streams,
        device = device,
        fallbackRuntimeMinutes = fallbackRuntimeMinutes,
        blacklist = blacklist,
        softCapMbps = softCapMbps,
    ).any { it.streamClass == EasyModeClass.CLASS_A_SAFE_HTTP }

    fun canReuseCachedLinkForEasyMode(
        cachedAddonName: String?,
        activeAddonNames: Collection<String>,
        serverSourceNames: Collection<String> = emptyList(),
        isBlacklisted: Boolean,
    ): Boolean {
        if (isBlacklisted) return false
        val normalizedCached = cachedAddonName?.trim()?.lowercase(Locale.US).orEmpty()
        if (normalizedCached.isEmpty()) return true
        val activeNormalized = HashSet<String>(activeAddonNames.size + serverSourceNames.size)
        activeAddonNames.forEach { name ->
            val normalized = name.trim().lowercase(Locale.US)
            if (normalized.isNotEmpty()) activeNormalized.add(normalized)
        }
        serverSourceNames.forEach { name ->
            val normalized = name.trim().lowercase(Locale.US)
            if (normalized.isNotEmpty()) activeNormalized.add(normalized)
        }
        return normalizedCached in activeNormalized
    }

    fun hasIdealEarlyPickCandidate(
        ranked: List<EasyModeRankedCandidate>,
        device: DeviceCapabilityProfile,
    ): Boolean {
        val minIdealResolution = minOf(1080, device.effectiveMaxHeight)
        return ranked.any {
            !it.isSafetyNetFallback &&
                !it.isForeignDubOnly &&
                it.streamClass == EasyModeClass.CLASS_A_SAFE_HTTP &&
                it.resolution >= minIdealResolution
        }
    }

    private fun buildSafetyNetFallback(
        streams: List<Stream>,
        blacklist: SessionBadStreamBlacklistStore,
        fallbackRuntimeMinutes: Int?,
        softCapMbps: Double,
        maxDisplayHeight: Int,
    ): List<EasyModeRankedCandidate> {
        val playable = ArrayList<Pair<Int, Stream>>()
        for (index in streams.indices) {
            val stream = streams[index]
            if (!isPlayableTarget(stream)) continue
            if (blacklist.isBlacklisted(stream)) continue
            playable.add(index to stream)
        }
        if (playable.isEmpty()) return emptyList()

        val preferred = playable.filter { (_, stream) ->
            val text = cardText(stream)
            val explicitlyNotCached = stream.debridCacheStatus?.state == StreamDebridCacheState.NOT_CACHED ||
                stream.clientResolve?.isCached == false
            !CAM_TS_REGEX.containsMatchIn(text) && !explicitlyNotCached
        }
        val pool = if (preferred.isNotEmpty()) preferred else playable

        val candidates = pool.map { (index, stream) ->
            val text = cardText(stream)
            val parsed = stream.clientResolve?.stream?.raw?.parsed
            val bitrate = SmartSmoothStreamRanker.extractBitrateMbps(
                stream = stream,
                combinedText = text,
                fallbackRuntimeMinutes = fallbackRuntimeMinutes,
            )
            val streamClass = when {
                stream.isTorrent() -> EasyModeClass.CLASS_D_P2P_TORRENT
                bitrate == null -> EasyModeClass.CLASS_B_UNKNOWN_HTTP
                bitrate <= softCapMbps -> EasyModeClass.CLASS_A_SAFE_HTTP
                else -> EasyModeClass.CLASS_C_HIGH_BITRATE_FALLBACK
            }
            val resolution = detectResolution(
                text = text,
                quality = stream.quality,
                qualityValue = stream.qualityValue,
                parsedResolution = parsed?.resolution,
            )
            EasyModeRankedCandidate(
                stream = stream,
                streamClass = streamClass,
                resolution = resolution,
                effectiveBitrateMbps = bitrate,
                sourceQualityRank = detectSourceQualityRank(text),
                isHls = isHlsUrl(stream.getStreamUrl()),
                originalIndex = index,
                isSafetyNetFallback = true,
            )
        }

        return candidates.sortedWith(
            Comparator { a, b ->
                val aBucket = when {
                    a.effectiveBitrateMbps != null && a.effectiveBitrateMbps <= softCapMbps -> 0
                    a.effectiveBitrateMbps == null -> 1
                    else -> 2
                }
                val bBucket = when {
                    b.effectiveBitrateMbps != null && b.effectiveBitrateMbps <= softCapMbps -> 0
                    b.effectiveBitrateMbps == null -> 1
                    else -> 2
                }
                val bucketCmp = aBucket.compareTo(bBucket)
                if (bucketCmp != 0) return@Comparator bucketCmp

                if (a.effectiveBitrateMbps != null && b.effectiveBitrateMbps != null) {
                    val brCmp = a.effectiveBitrateMbps.compareTo(b.effectiveBitrateMbps)
                    if (brCmp != 0) return@Comparator brCmp
                }

                val aTorrent = if (a.stream.isTorrent()) 1 else 0
                val bTorrent = if (b.stream.isTorrent()) 1 else 0
                val torrentCmp = aTorrent.compareTo(bTorrent)
                if (torrentCmp != 0) return@Comparator torrentCmp

                val aFits = if (a.resolution in 1..maxDisplayHeight) 1 else 0
                val bFits = if (b.resolution in 1..maxDisplayHeight) 1 else 0
                val fitCmp = bFits.compareTo(aFits)
                if (fitCmp != 0) return@Comparator fitCmp

                val resCmp = b.resolution.compareTo(a.resolution)
                if (resCmp != 0) return@Comparator resCmp

                a.originalIndex.compareTo(b.originalIndex)
            }
        )
    }

    fun isHlsUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val normalized = url.substringBefore('#').substringBefore('?').lowercase(Locale.US)
        return normalized.endsWith(".m3u8") || normalized.contains(".m3u8/")
    }

    private fun isPlayableTarget(stream: Stream): Boolean {
        if (SmartSmoothStreamRanker.isNonVideoCard(stream)) return false
        if (stream.isExternal()) return false
        return !stream.getStreamUrl().isNullOrBlank() ||
            stream.isTorrent() ||
            stream.isDirectDebrid() ||
            stream.serverTarget != null ||
            stream.youTubeIdToResolve() != null
    }

    private fun isUncached(stream: Stream, text: String): Boolean {
        val state = stream.debridCacheStatus?.state
        if (state == StreamDebridCacheState.NOT_CACHED) return true
        if (stream.clientResolve?.isCached == false) return true
        if (stream.getStreamUrl().isNullOrBlank() && state == StreamDebridCacheState.CHECKING) return true
        if (text.contains("⏳") || text.contains("⌛")) return true
        if (UNCACHED_TEXT_REGEX.containsMatchIn(text)) return true
        val explicitlyCached = state == StreamDebridCacheState.CACHED || stream.clientResolve?.isCached == true
        if (!explicitlyCached && DOWNLOAD_TEXT_REGEX.containsMatchIn(text)) return true
        return false
    }

    /**
     * Strictly excludes [Stream.addonName] so classification never depends on addon identity.
     */
    private fun cardText(stream: Stream): String = buildString {
        stream.name?.let { append(it).append(' ') }
        stream.title?.let { append(it).append(' ') }
        stream.description?.let { append(it).append(' ') }
        stream.behaviorHints?.filename?.let { append(it).append(' ') }
        stream.clientResolve?.stream?.raw?.filename?.let { append(it).append(' ') }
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
            else -> 0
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
}
