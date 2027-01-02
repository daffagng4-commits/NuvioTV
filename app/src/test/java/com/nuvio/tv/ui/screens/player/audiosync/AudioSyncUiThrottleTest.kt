package com.nuvio.tv.ui.screens.player.audiosync

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSyncUiThrottleTest {

    @Test
    fun busyHelperDetectsAnyActiveHudOrOverlay() {
        assertFalse(
            isPlayerOverlayBusyForAudioSync(
                showControls = false,
                showSubtitleOverlay = false,
                showAudioOverlay = false,
                showSourcesPanel = false,
                showEpisodesPanel = false,
                showChaptersPanel = false,
                showSpeedDialog = false,
                showSubtitleTimingDialog = false,
                showSubtitleStylePanel = false,
                hasSubtitleSyncPanel = false,
            ),
        )
        assertTrue(
            isPlayerOverlayBusyForAudioSync(
                showControls = true,
                showSubtitleOverlay = false,
                showAudioOverlay = false,
                showSourcesPanel = false,
                showEpisodesPanel = false,
                showChaptersPanel = false,
                showSpeedDialog = false,
                showSubtitleTimingDialog = false,
                showSubtitleStylePanel = false,
                hasSubtitleSyncPanel = false,
            ),
        )
        assertTrue(
            isPlayerOverlayBusyForAudioSync(
                showControls = false,
                showSubtitleOverlay = false,
                showAudioOverlay = false,
                showSourcesPanel = false,
                showEpisodesPanel = false,
                showChaptersPanel = false,
                showSpeedDialog = false,
                showSubtitleTimingDialog = false,
                showSubtitleStylePanel = false,
                hasSubtitleSyncPanel = true,
            ),
        )
    }

    @Test
    fun throttlePausesUntilResumedOrCancelled() {
        AudioSyncUiThrottle.setOverlayActive(true)
        try {
            val finished = AtomicBoolean(false)
            val cancelled = AtomicBoolean(false)
            val worker = thread {
                AudioSyncUiThrottle.awaitIfPaused { cancelled.get() }
                finished.set(true)
            }
            Thread.sleep(60)
            assertFalse(finished.get())
            AudioSyncUiThrottle.setOverlayActive(false)
            worker.join(1_000)
            assertTrue(finished.get())

            AudioSyncUiThrottle.setOverlayActive(true)
            cancelled.set(true)
            AudioSyncUiThrottle.awaitIfPaused { cancelled.get() }
            assertTrue(AudioSyncUiThrottle.isPaused())
        } finally {
            AudioSyncUiThrottle.setOverlayActive(false)
        }
    }
}
