package com.nuvio.tv.ui.screens.player

import androidx.media3.common.MimeTypes

data class IptvLiveStartupConfig(
    val isFastStartLive: Boolean,
    val bypassMimeProbe: Boolean,
    val bypassClipPlaylistProbe: Boolean,
    val bypassAfrPreflight: Boolean,
    val bypassLibass: Boolean,
    val forceSingleConnectionNoVodCache: Boolean,
    val useLowLatencyLoadControl: Boolean,
)

object IptvLiveStartupPolicy {
    const val LIVE_MIN_BUFFER_MS = 4_000
    const val LIVE_MAX_BUFFER_MS = 12_000
    const val LIVE_BUFFER_FOR_PLAYBACK_MS = 1_000
    const val LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000
    const val LIVE_BACK_BUFFER_MS = 0

    fun resolve(
        isIptvLiveSession: Boolean,
        contentType: String?,
    ): IptvLiveStartupConfig {
        val live = isIptvLiveSession || LivePlaybackUiPolicy.isLiveContentType(contentType)
        return IptvLiveStartupConfig(
            isFastStartLive = live,
            bypassMimeProbe = live,
            bypassClipPlaylistProbe = live,
            bypassAfrPreflight = live,
            bypassLibass = live,
            forceSingleConnectionNoVodCache = live,
            useLowLatencyLoadControl = live,
        )
    }

    fun resolveZeroProbeMimeType(
        url: String,
        existingMimeType: String? = null,
    ): String? {
        if (!existingMimeType.isNullOrBlank()) return existingMimeType
        val cleanPath = url.substringBefore('#').substringBefore('?').lowercase()
        return when {
            cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".m3u") -> MimeTypes.APPLICATION_M3U8
            cleanPath.endsWith(".ts") || cleanPath.endsWith(".mts") || cleanPath.endsWith(".m2ts") -> MimeTypes.VIDEO_MP2T
            else -> null
        }
    }
}
