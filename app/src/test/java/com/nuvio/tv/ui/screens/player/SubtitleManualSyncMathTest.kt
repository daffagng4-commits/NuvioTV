package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleTextRetimer
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleManualSyncMathTest {

    @Test
    fun fpsPresetsProduceExpectedScaleAndMapping() {
        val to25 = SubtitleManualSyncMath.computeFpsPresetTransform(
            FpsConversionPreset.FPS_23976_TO_25,
            currentDelayMs = 500,
        )
        assertEquals(23.976 / 25.0, to25.scale, 1e-6)
        assertEquals(500.0, to25.offsetMs, 1e-6)
        val mappedUs = to25.toSyncModel().mediaTimeUs(100_000_000L)
        assertNotNull(mappedUs)
        assertEquals(96_404_000L, mappedUs!!)

        val to23976 = SubtitleManualSyncMath.computeFpsPresetTransform(
            FpsConversionPreset.FPS_25_TO_23976,
            currentDelayMs = 0,
        )
        assertEquals(25.0 / 23.976, to23976.scale, 1e-6)
    }

    @Test
    fun twoPointCalibrationComputesExactScaleAndOffset() {
        val scaleTruth = 1.04
        val offsetTruth = 2_000.0
        val cue1 = 58_000L
        val anchor1 = ManualSyncAnchor(
            videoMs = (cue1 * scaleTruth + offsetTruth).toLong(),
            cueMs = cue1,
        )
        val cue2 = 658_000L
        val video2 = (cue2 * scaleTruth + offsetTruth).toLong()
        val anchor2 = ManualSyncAnchor(videoMs = video2, cueMs = cue2)

        val result = SubtitleManualSyncMath.computeTwoPointTransform(anchor1, anchor2)
        assertTrue(result is TwoPointCalibrationResult.Success)
        val success = result as TwoPointCalibrationResult.Success
        assertEquals(false, success.clamped)
        assertEquals(scaleTruth, success.transform.scale, 1e-3)
        assertTrue(abs(success.transform.offsetMs - offsetTruth) < 100.0)
    }

    @Test
    fun twoPointCalibrationClampsExtremeScale() {
        val anchor1 = ManualSyncAnchor(videoMs = 60_000L, cueMs = 60_000L)
        val anchor2 = ManualSyncAnchor(videoMs = 240_000L, cueMs = 100_000L) // rawScale = 4.5
        val result = SubtitleManualSyncMath.computeTwoPointTransform(anchor1, anchor2)
        assertTrue(result is TwoPointCalibrationResult.Success)
        val success = result as TwoPointCalibrationResult.Success
        assertTrue(success.clamped)
        assertEquals(SubtitleManualSyncMath.TWO_POINT_MAX_SCALE, success.transform.scale, 1e-6)

        val slowAnchor2 = ManualSyncAnchor(videoMs = 180_000L, cueMs = 400_000L) // rawScale < 0.90
        val slowResult = SubtitleManualSyncMath.computeTwoPointTransform(anchor1, slowAnchor2)
        assertTrue(slowResult is TwoPointCalibrationResult.Success)
        val slowSuccess = slowResult as TwoPointCalibrationResult.Success
        assertTrue(slowSuccess.clamped)
        assertEquals(SubtitleManualSyncMath.TWO_POINT_MIN_SCALE, slowSuccess.transform.scale, 1e-6)
    }

    @Test
    fun twoPointCalibrationRejectsTooCloseOrInvalidOrder() {
        val a = ManualSyncAnchor(videoMs = 60_000L, cueMs = 60_000L)
        val bTooClose = ManualSyncAnchor(videoMs = 95_000L, cueMs = 95_000L)
        assertTrue(
            SubtitleManualSyncMath.computeTwoPointTransform(a, bTooClose)
                is TwoPointCalibrationResult.TooClose
        )

        val bReversedCue = ManualSyncAnchor(videoMs = 180_000L, cueMs = 50_000L)
        assertTrue(
            SubtitleManualSyncMath.computeTwoPointTransform(a, bReversedCue)
                is TwoPointCalibrationResult.InvalidOrder
        )
    }

    @Test
    fun srtTextRetimerWithSyncModelRewritesTimestamps() {
        val srt = """
            1
            00:00:10,000 --> 00:00:12,000
            Halo dunia

            2
            00:01:00,000 --> 00:01:03,000
            Baris kedua
        """.trimIndent()
        val model = ManualSyncTransform(scale = 1.0, offsetMs = 2_500.0).toSyncModel()
        val retimed = AutoSyncSubtitleTextRetimer.retime(srt, model)
        assertNotNull(retimed)
        assertTrue(retimed!!.contains("00:00:12,500 --> 00:00:14,500"))
        assertTrue(retimed.contains("00:01:02,500 --> 00:01:05,500"))
        assertTrue(retimed.contains("Halo dunia"))
    }
}
