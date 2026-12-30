package com.nuvio.tv.ui.screens.player.audiosync

import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSyncDiagnosticsAndSettingsTest {

    @Test
    fun `fallbackEnabled defaults to true when nothing is stored and preserves explicit false`() {
        val store = mutableMapOf<String, Boolean>()
        val strings = mutableMapOf<String, String>()
        AudioSyncSettings.installPersistence(
            load = { key -> store[key] },
            save = { key, value -> store[key] = value },
            loadString = { key -> strings[key] },
            saveString = { key, value -> strings[key] = value },
        )
        assertTrue(AudioSyncSettings.fallbackEnabled.value)

        AudioSyncSettings.setFallbackEnabled(false)
        assertFalse(AudioSyncSettings.fallbackEnabled.value)
        assertEquals(false, store["audio_sync_fallback_enabled"])

        // Re-installing persistence with stored false must keep it false.
        AudioSyncSettings.installPersistence(
            load = { key -> store[key] },
            save = { key, value -> store[key] = value },
            loadString = { key -> strings[key] },
            saveString = { key, value -> strings[key] = value },
        )
        assertFalse(AudioSyncSettings.fallbackEnabled.value)

        // Restore default true for subsequent tests in the same JVM.
        AudioSyncSettings.installPersistence(
            load = { null },
            save = { _, _ -> },
            loadString = { null },
            saveString = { _, _ -> },
        )
        assertTrue(AudioSyncSettings.fallbackEnabled.value)
    }

    @Test
    fun `SubtitleSyncStatus preserves Estimated and keeps uiSnapshot when disarm clears without UI`() {
        SubtitleSyncStatus.clear(clearUi = true)
        SubtitleSyncStatus.publish(AudioSyncStatus.Estimated(offsetMs = 1_250L))
        assertEquals(AudioSyncStatus.Estimated(1_250L), SubtitleSyncStatus.status.value)

        val failureSnapshot = SubtitleSyncUiSnapshot(
            subtitleUrl = "https://sub.example/a.ass",
            engineLabel = "ExoPlayer+libass",
            phase = SubtitleSyncPhase.Failed("NO_SUBTITLE_TRACKS"),
            detailLine = "ExoPlayer+libass • Ref: tidak ada • gagal (NO_SUBTITLE_TRACKS)",
        )
        SubtitleSyncStatus.publishUiSnapshot(failureSnapshot)
        SubtitleSyncStatus.clear(clearUi = false)
        assertNull(SubtitleSyncStatus.status.value)
        assertEquals(failureSnapshot, SubtitleSyncStatus.uiSnapshot.value)

        SubtitleSyncStatus.clearUiSnapshotIfDifferent("https://sub.example/a.ass")
        assertNotNull(SubtitleSyncStatus.uiSnapshot.value)

        SubtitleSyncStatus.clearUiSnapshotIfDifferent("https://sub.example/b.srt")
        assertNull(SubtitleSyncStatus.uiSnapshot.value)
    }

    @Test
    fun `shouldReportNoAudioSignal triggers at 15 seconds only when zero audio reached VAD`() {
        assertFalse(
            shouldReportNoAudioSignal(
                isPlayingElapsedMs = 14_999L,
                decodedMs = 0L,
                playbackMs = 0L,
                analysedSeconds = 0.0,
                alreadyReported = false,
                isModelConfirmed = false,
            ),
        )
        assertTrue(
            shouldReportNoAudioSignal(
                isPlayingElapsedMs = 15_000L,
                decodedMs = 0L,
                playbackMs = 0L,
                analysedSeconds = 0.0,
                alreadyReported = false,
                isModelConfirmed = false,
            ),
        )
        assertFalse(
            shouldReportNoAudioSignal(
                isPlayingElapsedMs = 20_000L,
                decodedMs = 500L,
                playbackMs = 0L,
                analysedSeconds = 0.0,
                alreadyReported = false,
                isModelConfirmed = false,
            ),
        )
        assertFalse(
            shouldReportNoAudioSignal(
                isPlayingElapsedMs = 20_000L,
                decodedMs = 0L,
                playbackMs = 0L,
                analysedSeconds = 0.0,
                alreadyReported = true,
                isModelConfirmed = false,
            ),
        )
    }

    @Test
    fun `decideAudioSyncFailureFallback prefers next primary addon on Failed or AudioNoSignal`() {
        assertEquals(
            AudioSyncFailureFallbackAction.TRY_NEXT_PRIMARY_ADDON,
            decideAudioSyncFailureFallback(
                isStartupSearch = true,
                audioFailed = true,
                audioNoSignal = false,
                hasPrimaryFailoverCallback = true,
                selectedUrlAlreadyFailed = false,
                secondaryAlreadyAttempted = false,
            ),
        )
        assertEquals(
            AudioSyncFailureFallbackAction.TRY_NEXT_PRIMARY_ADDON,
            decideAudioSyncFailureFallback(
                isStartupSearch = true,
                audioFailed = false,
                audioNoSignal = true,
                hasPrimaryFailoverCallback = true,
                selectedUrlAlreadyFailed = false,
                secondaryAlreadyAttempted = false,
            ),
        )
        assertEquals(
            AudioSyncFailureFallbackAction.TRY_SECONDARY_LANGUAGE,
            decideAudioSyncFailureFallback(
                isStartupSearch = true,
                audioFailed = true,
                audioNoSignal = false,
                hasPrimaryFailoverCallback = true,
                selectedUrlAlreadyFailed = true,
                secondaryAlreadyAttempted = false,
            ),
        )
        assertEquals(
            AudioSyncFailureFallbackAction.TRY_SECONDARY_LANGUAGE,
            decideAudioSyncFailureFallback(
                isStartupSearch = true,
                audioFailed = false,
                audioNoSignal = true,
                hasPrimaryFailoverCallback = false,
                selectedUrlAlreadyFailed = false,
                secondaryAlreadyAttempted = false,
            ),
        )
        assertEquals(
            AudioSyncFailureFallbackAction.NONE,
            decideAudioSyncFailureFallback(
                isStartupSearch = false,
                audioFailed = true,
                audioNoSignal = true,
                hasPrimaryFailoverCallback = true,
                selectedUrlAlreadyFailed = false,
                secondaryAlreadyAttempted = false,
            ),
        )
        assertEquals(
            AudioSyncFailureFallbackAction.NONE,
            decideAudioSyncFailureFallback(
                isStartupSearch = true,
                audioFailed = true,
                audioNoSignal = false,
                hasPrimaryFailoverCallback = true,
                selectedUrlAlreadyFailed = true,
                secondaryAlreadyAttempted = true,
            ),
        )
    }

    @Test
    fun `AutoSyncToastPolicy and deduplicator handle takeover, MPV, disabled, and NO_FIT cleanly`() {
        assertEquals(
            AutoSyncToastKind.AUDIO_TAKEOVER,
            AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                outcome = AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS,
                engineIsMpv = false,
                audioSyncEnabled = true,
                tookOverWithAudio = true,
            ),
        )
        assertEquals(
            AutoSyncToastKind.MPV_UNSUPPORTED,
            AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                outcome = AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS,
                engineIsMpv = true,
                audioSyncEnabled = true,
                tookOverWithAudio = false,
            ),
        )
        assertEquals(
            AutoSyncToastKind.AUDIO_SYNC_OFF,
            AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                outcome = AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE,
                engineIsMpv = false,
                audioSyncEnabled = false,
                tookOverWithAudio = false,
            ),
        )
        assertEquals(
            AutoSyncToastKind.NO_FIT,
            AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                outcome = AutoSyncAnalysisOutcome.NO_FIT,
                engineIsMpv = false,
                audioSyncEnabled = true,
                tookOverWithAudio = false,
            ),
        )
        assertEquals(
            AutoSyncToastKind.SUBTITLE_UNAVAILABLE,
            AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                outcome = AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE,
                engineIsMpv = false,
                audioSyncEnabled = true,
                tookOverWithAudio = false,
            ),
        )

        val owner = Any()
        try {
            assertTrue(
                AutoSyncToastDeduplicator.shouldEmit(owner, "http://s/1.mkv", "http://sub/1.srt", AutoSyncToastKind.AUDIO_TAKEOVER),
            )
            assertFalse(
                AutoSyncToastDeduplicator.shouldEmit(owner, "http://s/1.mkv", "http://sub/1.srt", AutoSyncToastKind.AUDIO_TAKEOVER),
            )
            assertTrue(
                AutoSyncToastDeduplicator.shouldEmit(owner, "http://s/1.mkv", "http://sub/1.srt", AutoSyncToastKind.AUDIO_SYNCED),
            )
            assertTrue(
                AutoSyncToastDeduplicator.shouldEmit(owner, "http://s/2.mkv", "http://sub/1.srt", AutoSyncToastKind.AUDIO_TAKEOVER),
            )
        } finally {
            AutoSyncToastDeduplicator.clear(owner)
        }
    }

    @Test
    fun `SubtitleSyncDiagnosticsFormatter produces concise secret-free summary`() {
        val diag = AudioSubtitleSyncController.LiveDiagnostics(
            decoderName = "ffmpeg",
            workerState = "running",
            encodedSamples = 120L,
            decodedMs = 24_000L,
            playbackMs = 0L,
            analysedSeconds = 24.2,
            speechSeconds = 9.4,
            liveOnly = false,
            decoderUnavailable = false,
            lastError = null,
        )
        val line = SubtitleSyncDiagnosticsFormatter.buildAudioDetailLine(
            engineLabel = "ExoPlayer+libass",
            refOutcome = AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS,
            diag = diag,
        )
        assertEquals("ExoPlayer+libass • Ref: tidak ada • Dec: ffmpeg • Audio: 24s (dialog 9s)", line)
        assertEquals("+1.3s", SubtitleSyncDiagnosticsFormatter.formatOffsetMs(1_260L))
        assertEquals("-450ms", SubtitleSyncDiagnosticsFormatter.formatOffsetMs(-450L))
    }
}
