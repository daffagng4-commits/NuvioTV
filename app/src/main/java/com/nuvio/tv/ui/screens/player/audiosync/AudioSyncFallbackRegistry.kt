package com.nuvio.tv.ui.screens.player.audiosync

import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import java.util.WeakHashMap

/**
 * Pure takeover predicate: Audio Sync takes over when AutoSync lacks a usable container
 * reference or is inconclusive, never when the subtitle failed to load or is a confirmed NO_FIT.
 */
internal fun shouldTakeOverWithAudio(outcome: AutoSyncAnalysisOutcome?): Boolean =
    outcome != AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE &&
        outcome != AutoSyncAnalysisOutcome.NO_FIT

/**
 * Holds one [AudioSyncFallback] per [PlayerRuntimeController] in a synchronized [WeakHashMap]
 * so lifecycle hooks stay out of `PlayerRuntimeController.kt` (matching [AudioSyncTaps]).
 */
internal object AudioSyncFallbackRegistry {
    internal interface Handle {
        fun stop(restoreOriginalOnMpv: Boolean = false, clearUiSnapshot: Boolean = true)
        fun release()
    }

    private class Entry<T : Any>(
        val sourceUrl: String,
        val playerIdentity: Any?,
        val fallback: T,
        val handle: Handle,
    )

    private val lock = Any()
    private val entries = WeakHashMap<Any, Entry<*>>()

    fun getOrCreate(
        owner: PlayerRuntimeController,
        sourceUrl: String,
        player: ExoPlayer,
        factory: () -> AudioSyncFallback?,
    ): AudioSyncFallback? = getOrCreateManaged(
        owner = owner,
        sourceUrl = sourceUrl,
        playerIdentity = player,
        factory = factory,
        asHandle = { instance ->
            object : Handle {
                override fun stop(restoreOriginalOnMpv: Boolean, clearUiSnapshot: Boolean) =
                    instance.stop(restoreOriginalOnMpv, clearUiSnapshot)
                override fun release() = instance.release()
            }
        },
    )

    internal fun <T : Any> getOrCreateManaged(
        owner: Any,
        sourceUrl: String,
        playerIdentity: Any? = null,
        factory: () -> T?,
        asHandle: (T) -> Handle,
    ): T? {
        var stale: Handle? = null
        val cached: T? = synchronized(lock) {
            val existing = entries[owner]
            if (existing != null &&
                existing.sourceUrl == sourceUrl &&
                existing.playerIdentity === playerIdentity
            ) {
                @Suppress("UNCHECKED_CAST")
                return@synchronized existing.fallback as T
            }
            if (existing != null) {
                entries.remove(owner)
                stale = existing.handle
            }
            null
        }
        // Release stale fallback outside lock before creating a new one so AudioSyncTaps detach/attach stays ordered.
        stale?.release()
        if (cached != null) return cached

        val created = factory() ?: return null
        val handle = asHandle(created)
        var displaced: Handle? = null
        val winner: T = synchronized(lock) {
            val existing = entries[owner]
            if (existing != null &&
                existing.sourceUrl == sourceUrl &&
                existing.playerIdentity === playerIdentity
            ) {
                displaced = handle
                @Suppress("UNCHECKED_CAST")
                existing.fallback as T
            } else {
                if (existing != null) displaced = existing.handle
                entries[owner] = Entry(sourceUrl, playerIdentity, created, handle)
                created
            }
        }
        displaced?.release()
        return winner
    }

    fun stop(owner: Any, restoreOriginalOnMpv: Boolean = false, clearUiSnapshot: Boolean = true) {
        val handle = synchronized(lock) { entries[owner]?.handle }
        handle?.stop(restoreOriginalOnMpv, clearUiSnapshot)
    }

    fun release(owner: Any) {
        val handle = synchronized(lock) { entries.remove(owner)?.handle }
        handle?.release()
    }

    internal fun contains(owner: Any): Boolean = synchronized(lock) {
        entries.containsKey(owner)
    }
}
