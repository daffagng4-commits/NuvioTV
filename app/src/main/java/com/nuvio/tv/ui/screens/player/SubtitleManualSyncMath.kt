package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncModel
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncSegment

internal enum class FpsConversionPreset(
    val scale: Double,
    val shortLabel: String,
) {
    FPS_23976_TO_25(
        scale = 23.976 / 25.0,
        shortLabel = "23.976 → 25 fps",
    ),
    FPS_25_TO_23976(
        scale = 25.0 / 23.976,
        shortLabel = "25 → 23.976 fps",
    ),
}

internal data class ManualSyncAnchor(
    val videoMs: Long,
    val cueMs: Long,
)

internal data class ManualSyncTransform(
    val scale: Double,
    val offsetMs: Double,
) {
    fun toSyncModel(): SubtitleSyncModel = SubtitleSyncModel(
        listOf(
            SubtitleSyncSegment(
                fromMediaMs = 0L,
                scale = scale,
                shiftMs = offsetMs,
            ),
        ),
    )
}

internal sealed interface TwoPointCalibrationResult {
    data class Success(
        val transform: ManualSyncTransform,
        val clamped: Boolean,
    ) : TwoPointCalibrationResult

    data class TooClose(val separationMs: Long) : TwoPointCalibrationResult
    data object InvalidOrder : TwoPointCalibrationResult
}

internal object SubtitleManualSyncMath {
    const val TWO_POINT_MIN_SEPARATION_MS = 60_000L
    const val TWO_POINT_MIN_CUE_SEPARATION_MS = 30_000L
    const val TWO_POINT_MIN_SCALE = 0.90
    const val TWO_POINT_MAX_SCALE = 1.12

    fun computeFpsPresetTransform(
        preset: FpsConversionPreset,
        currentDelayMs: Int = 0,
    ): ManualSyncTransform = ManualSyncTransform(
        scale = preset.scale,
        offsetMs = currentDelayMs.toDouble(),
    )

    fun computeTwoPointTransform(
        first: ManualSyncAnchor,
        second: ManualSyncAnchor,
    ): TwoPointCalibrationResult {
        val (a, b) = if (first.videoMs <= second.videoMs) first to second else second to first
        val deltaVideoMs = b.videoMs - a.videoMs
        if (deltaVideoMs < TWO_POINT_MIN_SEPARATION_MS) {
            return TwoPointCalibrationResult.TooClose(deltaVideoMs)
        }
        val deltaCueMs = b.cueMs - a.cueMs
        if (deltaCueMs <= 0L) {
            return TwoPointCalibrationResult.InvalidOrder
        }
        if (deltaCueMs < TWO_POINT_MIN_CUE_SEPARATION_MS) {
            return TwoPointCalibrationResult.TooClose(deltaCueMs)
        }
        val rawScale = deltaVideoMs.toDouble() / deltaCueMs.toDouble()
        val clampedScale = rawScale.coerceIn(TWO_POINT_MIN_SCALE, TWO_POINT_MAX_SCALE)
        val offsetMs = b.videoMs.toDouble() - clampedScale * b.cueMs.toDouble()
        return TwoPointCalibrationResult.Success(
            transform = ManualSyncTransform(
                scale = clampedScale,
                offsetMs = offsetMs,
            ),
            clamped = rawScale != clampedScale,
        )
    }
}
