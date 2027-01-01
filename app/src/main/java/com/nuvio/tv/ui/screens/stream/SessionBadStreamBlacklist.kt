package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe, TTL-backed in-memory blacklist for stream URLs/hashes that failed
 * pre-flight health probes or player startup during the current app session.
 */
internal class SessionBadStreamBlacklistStore(
    val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = ConcurrentHashMap<String, Long>()

    val size: Int
        get() {
            pruneExpired()
            return entries.size
        }

    fun markBad(stream: Stream, reason: String? = null) {
        val expiresAt = clock() + ttlMs
        keysFor(stream).forEach { key ->
            entries[key] = expiresAt
        }
    }

    fun markBadUrl(
        url: String?,
        infoHash: String? = null,
        fileIdx: Int? = null,
        reason: String? = null,
    ) {
        val expiresAt = clock() + ttlMs
        keysForIdentity(url, infoHash, fileIdx).forEach { key ->
            entries[key] = expiresAt
        }
    }

    fun isBlacklisted(stream: Stream): Boolean {
        val now = clock()
        var found = false
        for (key in keysFor(stream)) {
            val expiresAt = entries[key] ?: continue
            if (expiresAt > now) {
                found = true
                break
            } else {
                entries.remove(key, expiresAt)
            }
        }
        return found
    }

    fun isBlacklistedUrl(
        url: String?,
        infoHash: String? = null,
        fileIdx: Int? = null,
    ): Boolean {
        val now = clock()
        var found = false
        for (key in keysForIdentity(url, infoHash, fileIdx)) {
            val expiresAt = entries[key] ?: continue
            if (expiresAt > now) {
                found = true
                break
            } else {
                entries.remove(key, expiresAt)
            }
        }
        return found
    }

    fun pruneExpired() {
        val now = clock()
        entries.entries.removeIf { it.value <= now }
    }

    fun clear() {
        entries.clear()
    }

    internal fun keysFor(stream: Stream): List<String> {
        val keys = ArrayList<String>(3)
        normalizeUrlKey(stream.getStreamUrl())?.let { keys.add(it) }
        normalizeHashKey(stream.getEffectiveInfoHash(), stream.getEffectiveFileIdx())?.let { keys.add(it) }
        stream.serverTarget?.let { keys.add("srv:${it.key()}") }
        stream.youTubeIdToResolve()?.let { keys.add("yt:$it") }
        return keys
    }

    internal fun keysForIdentity(
        url: String?,
        infoHash: String?,
        fileIdx: Int?,
    ): List<String> {
        val keys = ArrayList<String>(2)
        normalizeUrlKey(url)?.let { keys.add(it) }
        normalizeHashKey(infoHash, fileIdx)?.let { keys.add(it) }
        return keys
    }

    companion object {
        const val DEFAULT_TTL_MS = 30L * 60_000L

        fun normalizeUrlKey(url: String?): String? {
            val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return "url:${trimmed.substringBefore('#').lowercase(Locale.US)}"
        }

        fun normalizeHashKey(infoHash: String?, fileIdx: Int?): String? {
            val hash = infoHash?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: return null
            return "hash:$hash:${fileIdx ?: -1}"
        }
    }
}

internal object SessionBadStreamBlacklist {
    private val defaultStore = SessionBadStreamBlacklistStore()

    val store: SessionBadStreamBlacklistStore
        get() = defaultStore

    fun markBad(stream: Stream, reason: String? = null) = defaultStore.markBad(stream, reason)

    fun markBadUrl(
        url: String?,
        infoHash: String? = null,
        fileIdx: Int? = null,
        reason: String? = null,
    ) = defaultStore.markBadUrl(url, infoHash, fileIdx, reason)

    fun isBlacklisted(stream: Stream): Boolean = defaultStore.isBlacklisted(stream)

    fun isBlacklistedUrl(
        url: String?,
        infoHash: String? = null,
        fileIdx: Int? = null,
    ): Boolean = defaultStore.isBlacklistedUrl(url, infoHash, fileIdx)

    fun pruneExpired() = defaultStore.pruneExpired()

    fun clear() = defaultStore.clear()

    val size: Int
        get() = defaultStore.size
}
