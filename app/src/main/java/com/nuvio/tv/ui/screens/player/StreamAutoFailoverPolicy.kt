package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.stream.SessionBadStreamBlacklistStore
import java.util.Locale

internal const val MAX_STREAM_FAILOVER_ATTEMPTS = 3
internal const val INITIAL_BUFFER_FAILOVER_TIMEOUT_MS = 10_000L

internal object StreamAutoFailoverPolicy {
    fun isPlayableCandidate(stream: Stream): Boolean {
        if (stream.isExternal()) return false
        return !stream.getStreamUrl().isNullOrBlank() ||
            stream.isTorrent() ||
            stream.isDirectDebrid() ||
            stream.serverTarget != null ||
            stream.youTubeIdToResolve() != null
    }

    fun normalizeUrlKey(url: String?): String? {
        val trimmed = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.substringBefore('#').lowercase(Locale.US)
    }

    fun failoverKey(stream: Stream): String {
        normalizeUrlKey(stream.getStreamUrl())?.let { return "url:$it" }
        val hash = stream.getEffectiveInfoHash()?.lowercase(Locale.US)
        if (!hash.isNullOrBlank()) {
            return "hash:$hash:${stream.getEffectiveFileIdx() ?: -1}"
        }
        stream.serverTarget?.let { return "srv:${it.key()}" }
        stream.youTubeIdToResolve()?.let { return "yt:$it" }
        return "addon:${stream.addonName}|${stream.name.orEmpty()}|${stream.title.orEmpty()}"
    }

    fun shouldTriggerInitialBufferFailover(
        enabled: Boolean,
        hasRenderedFirstFrame: Boolean,
        isBuffering: Boolean,
        bufferingElapsedMs: Long,
        isReleasing: Boolean,
        isPausedByUser: Boolean,
        hasFatalError: Boolean,
    ): Boolean {
        if (!enabled || hasRenderedFirstFrame || !isBuffering) return false
        if (isReleasing || isPausedByUser || hasFatalError) return false
        return bufferingElapsedMs >= INITIAL_BUFFER_FAILOVER_TIMEOUT_MS
    }
}

internal class StreamAutoFailoverSession(
    val maxAttempts: Int = MAX_STREAM_FAILOVER_ATTEMPTS,
) {
    private val attemptedKeys = LinkedHashSet<String>()
    private var attemptsUsed = 0
    private var lockedOut = false

    val currentAttemptsUsed: Int
        get() = attemptsUsed

    fun startForStream(
        streamUrl: String?,
        infoHash: String? = null,
        fileIdx: Int? = null,
    ) {
        attemptedKeys.clear()
        attemptsUsed = 0
        lockedOut = false
        StreamAutoFailoverPolicy.normalizeUrlKey(streamUrl)?.let {
            attemptedKeys.add("url:$it")
        }
        val normalizedHash = infoHash?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (normalizedHash != null) {
            attemptedKeys.add("hash:$normalizedHash:${fileIdx ?: -1}")
        }
    }

    fun onPlaybackStartedNormally() {
        lockedOut = true
    }

    fun onUserCancelledOrSwitchedManually() {
        lockedOut = true
    }

    fun canAttempt(
        enabled: Boolean,
        hasRenderedFirstFrame: Boolean,
    ): Boolean {
        if (!enabled || hasRenderedFirstFrame || lockedOut) return false
        return attemptsUsed < maxAttempts
    }

    fun selectNextCandidate(
        enabled: Boolean,
        hasRenderedFirstFrame: Boolean,
        candidates: List<Stream>,
        currentUrl: String? = null,
        blacklist: SessionBadStreamBlacklistStore? = null,
    ): Stream? {
        if (!canAttempt(enabled, hasRenderedFirstFrame)) return null
        StreamAutoFailoverPolicy.normalizeUrlKey(currentUrl)?.let {
            attemptedKeys.add("url:$it")
        }
        val next = candidates.firstOrNull { stream ->
            StreamAutoFailoverPolicy.isPlayableCandidate(stream) &&
                StreamAutoFailoverPolicy.failoverKey(stream) !in attemptedKeys &&
                (blacklist == null || !blacklist.isBlacklisted(stream))
        } ?: return null
        attemptedKeys.add(StreamAutoFailoverPolicy.failoverKey(next))
        attemptsUsed += 1
        return next
    }
}
