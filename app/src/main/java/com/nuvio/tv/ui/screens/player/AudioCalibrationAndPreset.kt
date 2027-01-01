package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.NightMode
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class AudioSoundPreset(
    val nightMode: NightMode,
    val centerMixLevelDb: Int,
) {
    NORMAL(NightMode.OFF, 0),
    CLEAR_DIALOGUE(NightMode.LIGHT, 4),
    NIGHT_MODE(NightMode.STRONG, 2);

    companion object {
        fun matchingPreset(nightMode: NightMode, centerMixLevelDb: Int): AudioSoundPreset? =
            entries.firstOrNull {
                it.nightMode == nightMode && it.centerMixLevelDb == centerMixLevelDb
            }

        fun nextPreset(current: AudioSoundPreset?): AudioSoundPreset {
            val idx = if (current == null) -1 else entries.indexOf(current)
            return entries[(idx + 1) % entries.size]
        }
    }
}

internal object AvCalibrationPolicy {
    const val MIN_OFFSET_MS = -500
    const val MAX_OFFSET_MS = 500
    const val STEP_MS = 25
    const val PULSE_PERIOD_MS = 1_000L
    const val FLASH_DURATION_MS = 80L
    const val BEEP_FREQUENCY_HZ = 1_000
    const val BEEP_DURATION_MS = 40
    const val SAMPLE_RATE_HZ = 48_000

    fun clampOffsetMs(offsetMs: Int): Int =
        offsetMs.coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)

    fun stepOffsetMs(currentMs: Int, steps: Int): Int =
        clampOffsetMs(currentMs + steps * STEP_MS)

    fun formatOffsetMs(offsetMs: Int): String {
        val clamped = clampOffsetMs(offsetMs)
        return if (clamped > 0) "+$clamped ms" else "$clamped ms"
    }

    /**
     * Generates a short 16-bit mono PCM sine pulse with a brief 3 ms fade-in/out ramp
     * to prevent audible clicks at start/end.
     */
    fun generateSineBeepPcm16(
        frequencyHz: Int = BEEP_FREQUENCY_HZ,
        durationMs: Int = BEEP_DURATION_MS,
        sampleRateHz: Int = SAMPLE_RATE_HZ,
        amplitude: Double = 0.65,
    ): ShortArray {
        val sampleCount = ((sampleRateHz.toLong() * durationMs) / 1000L).toInt().coerceAtLeast(1)
        val fadeSamples = ((sampleRateHz.toLong() * 3L) / 1000L).toInt().coerceAtLeast(1)
        val pcm = ShortArray(sampleCount)
        val maxSample = Short.MAX_VALUE * amplitude.coerceIn(0.0, 1.0)
        for (i in 0 until sampleCount) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i >= sampleCount - fadeSamples -> (sampleCount - 1 - i).toDouble() / fadeSamples
                else -> 1.0
            }.coerceIn(0.0, 1.0)
            val angle = 2.0 * PI * frequencyHz * i / sampleRateHz
            pcm[i] = (sin(angle) * maxSample * env).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return pcm
    }
}
