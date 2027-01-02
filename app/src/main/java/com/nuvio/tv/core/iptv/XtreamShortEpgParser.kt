package com.nuvio.tv.core.iptv

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class XtreamShortEpgEntry(
    val title: String,
    val description: String? = null,
    val startEpochSec: Long? = null,
    val endEpochSec: Long? = null,
    val startLabel: String? = null,
    val endLabel: String? = null,
)

data class XtreamShortEpgSummary(
    val now: XtreamShortEpgEntry? = null,
    val next: XtreamShortEpgEntry? = null,
) {
    val isEmpty: Boolean
        get() = now == null && next == null
}

object XtreamShortEpgParser {
    private val BASE64_REGEX = Regex("^[A-Za-z0-9+/=\\r\\n]+$")
    private val DATE_PATTERNS = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss")

    fun parse(
        rawJson: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): XtreamShortEpgSummary {
        if (rawJson.isBlank()) return XtreamShortEpgSummary()
        val listings = runCatching {
            val root = JsonParser.parseString(rawJson)
            if (!root.isJsonObject) return@runCatching null
            root.asJsonObject.getAsJsonArray("epg_listings")
        }.getOrNull() ?: return XtreamShortEpgSummary()

        val entries = listings.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val obj = el.asJsonObject
            val title = decodeBase64OrPlain(obj.optString("title"))
                .trim()
                .takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val description = decodeBase64OrPlain(obj.optString("description"))
                .trim()
                .takeIf { it.isNotEmpty() }
            val startEpoch = obj.optLong("start_timestamp")
                ?: parseDateToEpochSec(obj.optString("start"), timeZone)
            val endEpoch = obj.optLong("stop_timestamp")
                ?: parseDateToEpochSec(obj.optString("end"), timeZone)
            XtreamShortEpgEntry(
                title = title,
                description = description,
                startEpochSec = startEpoch,
                endEpochSec = endEpoch,
                startLabel = formatTimeLabel(startEpoch, timeZone),
                endLabel = formatTimeLabel(endEpoch, timeZone),
            )
        }

        if (entries.isEmpty()) return XtreamShortEpgSummary()

        val activeIndex = entries.indexOfFirst { entry ->
            val s = entry.startEpochSec
            val e = entry.endEpochSec
            s != null && e != null && nowEpochSec in s until e
        }

        return if (activeIndex >= 0) {
            XtreamShortEpgSummary(
                now = entries[activeIndex],
                next = entries.getOrNull(activeIndex + 1),
            )
        } else {
            val upcoming = entries.filter { entry ->
                entry.endEpochSec == null || entry.endEpochSec > nowEpochSec
            }
            val chosen = upcoming.ifEmpty { entries }
            XtreamShortEpgSummary(
                now = chosen.getOrNull(0),
                next = chosen.getOrNull(1),
            )
        }
    }

    /**
     * Decodes UTF-8 Base64 values commonly returned by Xtream `get_short_epg`.
     * Falls back cleanly to plain text if the input is not valid Base64.
     */
    fun decodeBase64OrPlain(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return ""
        val compact = value.replace("\r", "").replace("\n", "")
        val looksBase64 = compact.length >= 4 &&
            compact.length % 4 == 0 &&
            BASE64_REGEX.matches(compact) &&
            !compact.contains(' ')
        if (!looksBase64) return value

        return runCatching {
            val bytes = decodeBase64Bytes(compact) ?: return@runCatching value
            val decoded = String(bytes, StandardCharsets.UTF_8)
            val hasBadControl = decoded.any { ch ->
                ch == '\uFFFD' || (ch.isISOControl() && ch != '\n' && ch != '\r' && ch != '\t')
            }
            if (decoded.isNotEmpty() && !hasBadControl) decoded else value
        }.getOrDefault(value)
    }

    private fun decodeBase64Bytes(input: String): ByteArray? {
        if (input.isEmpty() || input.length % 4 != 0) return null
        val out = java.io.ByteArrayOutputStream((input.length / 4) * 3)
        var i = 0
        while (i < input.length) {
            val c0 = b64Index(input[i])
            val c1 = b64Index(input[i + 1])
            val c2 = if (input[i + 2] == '=') -2 else b64Index(input[i + 2])
            val c3 = if (input[i + 3] == '=') -2 else b64Index(input[i + 3])
            if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) return null
            val triple = (c0 shl 18) or (c1 shl 12) or
                ((if (c2 >= 0) c2 else 0) shl 6) or
                (if (c3 >= 0) c3 else 0)
            out.write((triple ushr 16) and 0xFF)
            if (c2 >= 0) out.write((triple ushr 8) and 0xFF)
            if (c3 >= 0) out.write(triple and 0xFF)
            i += 4
        }
        return out.toByteArray()
    }

    private fun b64Index(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    private fun parseDateToEpochSec(raw: String?, timeZone: TimeZone): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        for (pattern in DATE_PATTERNS) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    this.timeZone = timeZone
                    isLenient = false
                }.parse(text)?.time
            }.getOrNull()
            if (parsed != null) return parsed / 1000L
        }
        return null
    }

    private fun formatTimeLabel(epochSec: Long?, timeZone: TimeZone): String? {
        if (epochSec == null || epochSec <= 0L) return null
        return SimpleDateFormat("HH:mm", Locale.US).apply {
            this.timeZone = timeZone
        }.format(Date(epochSec * 1000L))
    }

    private fun JsonObject.optString(key: String): String? {
        val el: JsonElement = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return runCatching { el.asString }.getOrNull()
    }

    private fun JsonObject.optLong(key: String): Long? {
        val text = optString(key)?.trim() ?: return null
        return text.toLongOrNull()
    }
}
