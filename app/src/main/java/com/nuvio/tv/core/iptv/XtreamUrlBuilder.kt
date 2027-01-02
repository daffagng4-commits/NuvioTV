package com.nuvio.tv.core.iptv

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object XtreamUrlBuilder {
    private val QUERY_CRED_REGEX = Regex(
        pattern = "([?&](?:username|password)=)([^&\\s\"'\\)\\]]+)",
        option = RegexOption.IGNORE_CASE,
    )
    private val PATH_CRED_REGEX = Regex(
        pattern = "(/(?:live|movie|series|timeshift)/)([^/\\s\"'\\)\\]]+)/([^/\\s\"'\\)\\]]+)/",
        option = RegexOption.IGNORE_CASE,
    )
    private val USERINFO_REGEX = Regex(
        pattern = "(https?://)([^/@\\s\"'\\)\\]]+)@",
        option = RegexOption.IGNORE_CASE,
    )

    fun normalizeBaseUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null

        val withScheme = if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "http://$trimmed"
        }

        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.host.isBlank()) return null

        val builder = parsed.newBuilder()
            .username("")
            .password("")
            .query(null)
            .fragment(null)

        val cleanedPath = parsed.encodedPath
            .replace(Regex("/player_api\\.php$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')

        builder.encodedPath(if (cleanedPath.isEmpty()) "/" else "$cleanedPath/")
        return builder.build().toString().trimEnd('/')
    }

    fun extractHost(rawUrl: String): String {
        val normalized = normalizeBaseUrl(rawUrl) ?: return ""
        val parsed = normalized.toHttpUrlOrNull() ?: return ""
        val defaultPort = (parsed.scheme == "http" && parsed.port == 80) ||
            (parsed.scheme == "https" && parsed.port == 443)
        return if (defaultPort) parsed.host else "${parsed.host}:${parsed.port}"
    }

    fun buildPlayerApiUrl(
        credentials: XtreamCredentials,
        action: String? = null,
        categoryId: String? = null,
        streamId: Int? = null,
        limit: Int? = null,
    ): String {
        val base = normalizeBaseUrl(credentials.serverUrl)
            ?: throw IllegalArgumentException("Invalid Xtream server URL")
        val baseHttpUrl = base.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid Xtream server URL")

        val builder = baseHttpUrl.newBuilder()
            .addPathSegment("player_api.php")
            .addQueryParameter("username", credentials.username)
            .addQueryParameter("password", credentials.password)

        if (!action.isNullOrBlank()) {
            builder.addQueryParameter("action", action)
        }
        if (!categoryId.isNullOrBlank()) {
            builder.addQueryParameter("category_id", categoryId)
        }
        if (streamId != null && streamId > 0) {
            builder.addQueryParameter("stream_id", streamId.toString())
        }
        if (limit != null && limit > 0) {
            builder.addQueryParameter("limit", limit.toString())
        }
        return builder.build().toString()
    }

    fun buildLiveStreamUrl(
        credentials: XtreamCredentials,
        streamId: Int,
        format: XtreamStreamFormat = credentials.preferredFormat,
    ): String {
        require(streamId > 0) { "streamId must be positive" }
        val base = normalizeBaseUrl(credentials.serverUrl)
            ?: throw IllegalArgumentException("Invalid Xtream server URL")
        val baseHttpUrl = base.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid Xtream server URL")

        return baseHttpUrl.newBuilder()
            .addPathSegment("live")
            .addPathSegment(credentials.username)
            .addPathSegment(credentials.password)
            .addPathSegment("$streamId.${format.extension}")
            .build()
            .toString()
    }

    fun swapLiveStreamFormat(
        url: String,
        targetFormat: XtreamStreamFormat,
    ): String? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val segments = parsed.pathSegments
        if (segments.isEmpty()) return null
        val last = segments.last()
        val lowerLast = last.lowercase()
        val currentExt = when {
            lowerLast.endsWith(".m3u8") -> "m3u8"
            lowerLast.endsWith(".ts") -> "ts"
            else -> return null
        }
        if (currentExt == targetFormat.extension) return null

        val stem = last.dropLast(currentExt.length + 1)
        if (stem.isEmpty()) return null
        val replacement = "$stem.${targetFormat.extension}"
        return parsed.newBuilder()
            .setPathSegment(segments.lastIndex, replacement)
            .build()
            .toString()
    }

    fun redactForLog(input: String): String {
        if (input.isEmpty()) return input
        var redacted = input
        redacted = USERINFO_REGEX.replace(redacted) { match ->
            "${match.groupValues[1]}<redacted>@"
        }
        redacted = QUERY_CRED_REGEX.replace(redacted) { match ->
            "${match.groupValues[1]}<redacted>"
        }
        redacted = PATH_CRED_REGEX.replace(redacted) { match ->
            "${match.groupValues[1]}<redacted>/<redacted>/"
        }
        return redacted
    }
}
