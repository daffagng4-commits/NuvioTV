package com.nuvio.tv.ui.screens.player

internal const val PLAYER_DOUBLE_BACK_EXIT_WINDOW_MS = 2_000L

internal enum class BackExitDecision {
    EXIT_NOW,
    SHOW_CONFIRM_TOAST,
}

internal object PlayerBackExitPolicy {
    fun decide(
        confirmEnabled: Boolean,
        hasOverlayOrError: Boolean,
        nowElapsedMs: Long,
        lastBackPressElapsedMs: Long?,
    ): BackExitDecision {
        if (!confirmEnabled || hasOverlayOrError) return BackExitDecision.EXIT_NOW
        if (lastBackPressElapsedMs != null &&
            nowElapsedMs >= lastBackPressElapsedMs &&
            (nowElapsedMs - lastBackPressElapsedMs) <= PLAYER_DOUBLE_BACK_EXIT_WINDOW_MS
        ) {
            return BackExitDecision.EXIT_NOW
        }
        return BackExitDecision.SHOW_CONFIRM_TOAST
    }
}
