package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerBackExitPolicyTest {

    @Test
    fun requiresSecondBackWithinTwoSecondsWhenEnabled() {
        assertEquals(
            BackExitDecision.SHOW_CONFIRM_TOAST,
            PlayerBackExitPolicy.decide(
                confirmEnabled = true,
                hasOverlayOrError = false,
                nowElapsedMs = 10_000L,
                lastBackPressElapsedMs = null,
            ),
        )
        assertEquals(
            BackExitDecision.EXIT_NOW,
            PlayerBackExitPolicy.decide(
                confirmEnabled = true,
                hasOverlayOrError = false,
                nowElapsedMs = 11_800L,
                lastBackPressElapsedMs = 10_000L,
            ),
        )
        assertEquals(
            BackExitDecision.SHOW_CONFIRM_TOAST,
            PlayerBackExitPolicy.decide(
                confirmEnabled = true,
                hasOverlayOrError = false,
                nowElapsedMs = 12_500L,
                lastBackPressElapsedMs = 10_000L,
            ),
        )
    }

    @Test
    fun exitsImmediatelyWhenDisabledOrOnErrorOverlay() {
        assertEquals(
            BackExitDecision.EXIT_NOW,
            PlayerBackExitPolicy.decide(
                confirmEnabled = false,
                hasOverlayOrError = false,
                nowElapsedMs = 10_000L,
                lastBackPressElapsedMs = null,
            ),
        )
        assertEquals(
            BackExitDecision.EXIT_NOW,
            PlayerBackExitPolicy.decide(
                confirmEnabled = true,
                hasOverlayOrError = true,
                nowElapsedMs = 10_000L,
                lastBackPressElapsedMs = null,
            ),
        )
    }
}
