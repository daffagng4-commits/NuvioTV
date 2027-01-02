package com.nuvio.tv.core.iptv

enum class XtreamStreamFormat(
    val extension: String,
    val label: String,
) {
    HLS_M3U8("m3u8", "HLS (.m3u8)"),
    MPEG_TS("ts", "MPEG-TS (.ts)");

    companion object {
        fun fromNameOrExtension(raw: String?): XtreamStreamFormat {
            val normalized = raw?.trim()?.lowercase().orEmpty()
            return when (normalized) {
                "m3u8", "hls_m3u8", "hls", ".m3u8" -> HLS_M3U8
                else -> MPEG_TS
            }
        }
    }
}

data class XtreamCredentials(
    val serverUrl: String,
    val username: String,
    val password: String,
    val preferredFormat: XtreamStreamFormat = XtreamStreamFormat.MPEG_TS,
) {
    override fun toString(): String {
        val safeHost = XtreamUrlBuilder.extractHost(serverUrl)
        return "XtreamCredentials(host='$safeHost', preferredFormat=$preferredFormat, username='<redacted>', password='<redacted>')"
    }
}

data class XtreamAccountInfo(
    val status: String,
    val expDate: String? = null,
    val activeCons: Int? = null,
    val maxConnections: Int? = null,
    val isTrial: Boolean = false,
    val allowedOutputFormats: List<String> = emptyList(),
) {
    val isActive: Boolean
        get() = status.equals("Active", ignoreCase = true)
}

data class XtreamLiveCategory(
    val categoryId: String,
    val categoryName: String,
)

data class XtreamLiveChannel(
    val streamId: Int,
    val name: String,
    val categoryId: String,
    val streamIcon: String? = null,
    val num: Int? = null,
)

/**
 * Credential-free pinned favorite channel stored locally.
 * NEVER add server URLs, usernames, passwords, or playable URLs to this model.
 */
data class XtreamFavoriteChannel(
    val streamId: Int,
    val name: String,
    val categoryId: String,
    val streamIcon: String? = null,
) {
    fun toLiveChannel(): XtreamLiveChannel = XtreamLiveChannel(
        streamId = streamId,
        name = name,
        categoryId = categoryId,
        streamIcon = streamIcon,
    )
}

sealed class XtreamVerifyResult {
    data class Success(val accountInfo: XtreamAccountInfo) : XtreamVerifyResult()
    data class Failure(val message: String, val httpCode: Int? = null) : XtreamVerifyResult()
}
