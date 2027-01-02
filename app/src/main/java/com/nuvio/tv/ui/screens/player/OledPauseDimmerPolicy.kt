package com.nuvio.tv.ui.screens.player

data class OledDimmerWakeResult(
    val consumed: Boolean,
    val shouldWake: Boolean,
    val nextPendingConsumeKeyUpCode: Int?,
)

object OledPauseDimmerPolicy {
    const val DEFAULT_TRIGGER_DELAY_MS = 90_000L
    const val DIMMER_OVERLAY_ALPHA = 0.90f

    fun shouldArmDimmer(
        enabled: Boolean,
        isPlaying: Boolean,
        isBuffering: Boolean,
        hasError: Boolean,
        hasRenderedFirstFrame: Boolean,
        hasBlockingModalOpen: Boolean,
    ): Boolean =
        enabled &&
            hasRenderedFirstFrame &&
            !isPlaying &&
            !isBuffering &&
            !hasError &&
            !hasBlockingModalOpen

    fun shouldActivateDimmer(
        enabled: Boolean,
        isPlaying: Boolean,
        isBuffering: Boolean,
        hasError: Boolean,
        hasRenderedFirstFrame: Boolean,
        hasBlockingModalOpen: Boolean,
        pausedElapsedMs: Long,
        thresholdMs: Long = DEFAULT_TRIGGER_DELAY_MS,
    ): Boolean =
        shouldArmDimmer(
            enabled = enabled,
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            hasError = hasError,
            hasRenderedFirstFrame = hasRenderedFirstFrame,
            hasBlockingModalOpen = hasBlockingModalOpen,
        ) && pausedElapsedMs >= thresholdMs

    /**
     * Handles remote key events for the OLED pause dimmer.
     *
     * CRITICAL: PlayerScreen invokes handleBackPress() on ACTION_UP for KEYCODE_BACK.
     * When the dimmer is active, ANY key ACTION_DOWN wakes the dimmer AND stores its
     * keyCode so the matching ACTION_UP is also consumed — ensuring pressing Back to
     * wake the screen never accidentally exits playback.
     */
    fun handleKeyEvent(
        dimmerActive: Boolean,
        pendingConsumeKeyUpCode: Int?,
        keyCode: Int,
        isActionDown: Boolean,
        isActionUp: Boolean,
    ): OledDimmerWakeResult {
        if (isActionUp && pendingConsumeKeyUpCode != null && pendingConsumeKeyUpCode == keyCode) {
            return OledDimmerWakeResult(
                consumed = true,
                shouldWake = false,
                nextPendingConsumeKeyUpCode = null,
            )
        }
        if (!dimmerActive) {
            return OledDimmerWakeResult(
                consumed = false,
                shouldWake = false,
                nextPendingConsumeKeyUpCode = pendingConsumeKeyUpCode,
            )
        }
        return when {
            isActionDown -> OledDimmerWakeResult(
                consumed = true,
                shouldWake = true,
                nextPendingConsumeKeyUpCode = keyCode,
            )
            isActionUp -> OledDimmerWakeResult(
                consumed = true,
                shouldWake = true,
                nextPendingConsumeKeyUpCode = null,
            )
            else -> OledDimmerWakeResult(
                consumed = true,
                shouldWake = false,
                nextPendingConsumeKeyUpCode = pendingConsumeKeyUpCode,
            )
        }
    }
}
