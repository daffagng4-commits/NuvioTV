package com.nuvio.tv.core.server

import java.util.concurrent.atomic.AtomicReference

data class HubRemoteState(
    val active: Boolean = false,
    val isLive: Boolean = false,
    val isPlaying: Boolean = false,
    val title: String = "",
    val subtitleDelayMs: Int = 0,
    val hasQuickRecall: Boolean = false,
)

/**
 * Thread-safe bridge connecting Companion Hub Tab 5 ("Remote") to the
 * currently active PlayerRuntimeController. Registered ONLY while the
 * player is alive and unregistered on release/clear.
 */
object CompanionHubPlayerBridge {
    val ALLOWED_SUB_DELAY_DELTAS: Set<Int> = setOf(-250, -100, 0, 100, 250)
    val ALLOWED_ACTIONS: Set<String> = setOf(
        "play_pause",
        "seek_back_10",
        "seek_fwd_10",
        "sub_delay_delta",
        "switch_source_auto",
        "iptv_prev",
        "iptv_next",
        "iptv_recall",
    )

    interface Listener {
        fun currentState(): HubRemoteState
        fun onAction(action: String, deltaMs: Int?): HubActionResult
    }

    private val listenerRef = AtomicReference<Listener?>(null)

    fun register(listener: Listener) {
        listenerRef.set(listener)
    }

    fun unregister(listener: Listener) {
        listenerRef.compareAndSet(listener, null)
    }

    fun isActive(): Boolean = listenerRef.get() != null

    fun currentState(): HubRemoteState {
        return listenerRef.get()?.currentState() ?: HubRemoteState(active = false)
    }

    fun dispatchAction(action: String, deltaMs: Int? = null): HubActionResult {
        val normalized = action.trim().lowercase()
        if (normalized !in ALLOWED_ACTIONS) {
            return HubActionResult(false, "Aksi remote tidak dikenal.")
        }
        if (normalized == "sub_delay_delta") {
            val safeDelta = deltaMs ?: 0
            if (safeDelta !in ALLOWED_SUB_DELAY_DELTAS) {
                return HubActionResult(false, "Delta delay subtitle tidak valid.")
            }
            val listener = listenerRef.get()
                ?: return HubActionResult(false, "Tidak ada video yang sedang diputar di TV.")
            return listener.onAction(normalized, safeDelta)
        }
        val listener = listenerRef.get()
            ?: return HubActionResult(false, "Tidak ada video yang sedang diputar di TV.")
        return listener.onAction(normalized, null)
    }

    internal fun resetForTest() {
        listenerRef.set(null)
    }
}
