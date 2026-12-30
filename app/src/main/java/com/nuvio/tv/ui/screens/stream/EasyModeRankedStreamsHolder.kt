package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight TTL-backed cache holding Easy Mode's ranked candidate list per
 * media request key so Player auto-failover and ErrorOverlay reuse the exact
 * same ranking order.
 */
internal object EasyModeRankedStreamsHolder {
    private const val DEFAULT_TTL_MS = 30L * 60_000L

    private data class Entry(
        val streams: List<Stream>,
        val expiresAtMs: Long,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun buildKey(
        type: String?,
        videoId: String?,
        season: Int?,
        episode: Int?,
    ): String = "${type.orEmpty()}|${videoId.orEmpty()}|${season ?: -1}|${episode ?: -1}"

    fun set(key: String, streams: List<Stream>) {
        if (key.isBlank()) return
        if (streams.isEmpty()) {
            entries.remove(key)
            return
        }
        entries[key] = Entry(
            streams = streams,
            expiresAtMs = System.currentTimeMillis() + DEFAULT_TTL_MS,
        )
    }

    fun get(key: String): List<Stream> {
        val entry = entries[key] ?: return emptyList()
        if (entry.expiresAtMs <= System.currentTimeMillis()) {
            entries.remove(key, entry)
            return emptyList()
        }
        return entry.streams
    }

    fun clear() {
        entries.clear()
    }
}
