package com.nuvio.tv.ui.screens.player.audiosync

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure helper determining whether heavy background Audio Sync / ASR work should yield
 * CPU while the user navigates Android TV player HUD or overlays.
 */
internal fun isPlayerOverlayBusyForAudioSync(
    showControls: Boolean,
    showSubtitleOverlay: Boolean,
    showAudioOverlay: Boolean,
    showSourcesPanel: Boolean,
    showEpisodesPanel: Boolean,
    showChaptersPanel: Boolean,
    showSpeedDialog: Boolean,
    showSubtitleTimingDialog: Boolean,
    showSubtitleStylePanel: Boolean,
    hasSubtitleSyncPanel: Boolean,
): Boolean =
    showControls ||
        showSubtitleOverlay ||
        showAudioOverlay ||
        showSourcesPanel ||
        showEpisodesPanel ||
        showChaptersPanel ||
        showSpeedDialog ||
        showSubtitleTimingDialog ||
        showSubtitleStylePanel ||
        hasSubtitleSyncPanel

/**
 * Lightweight bounded pause gate for Audio Sync background threads.
 * Never blocks indefinitely: waits in short slices and wakes immediately on resume
 * or cancellation so deadlocks and thread leaks cannot happen.
 */
internal object AudioSyncUiThrottle {
    private const val WAIT_SLICE_MS = 120L
    private val lock = Object()
    private val overlayActive = AtomicBoolean(false)

    fun setOverlayActive(active: Boolean) {
        val changed = overlayActive.getAndSet(active) != active
        if (changed && !active) {
            synchronized(lock) { lock.notifyAll() }
        }
    }

    fun isPaused(): Boolean = overlayActive.get()

    fun awaitIfPaused(isCancelled: () -> Boolean) {
        while (overlayActive.get() && !isCancelled()) {
            synchronized(lock) {
                if (!overlayActive.get() || isCancelled()) return
                try {
                    lock.wait(WAIT_SLICE_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }
}
