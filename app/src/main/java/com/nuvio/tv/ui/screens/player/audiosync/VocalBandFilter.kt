package com.nuvio.tv.ui.screens.player.audiosync

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Lightweight 2nd-order Butterworth Direct Form II Transposed biquad cascade for speech
 * pre-filtering at Silero VAD's 16 kHz input rate.
 *
 * - High-pass stage attenuates sub-bass rumble, explosions, and heavy orchestral bass.
 * - Optional low-pass stage attenuates high-frequency hiss/cymbals above speech formants.
 *
 * Zero allocations per sample. Thread-confined to [SpeechAnalyzer]'s single-threaded feed.
 */
internal class VocalBandFilter(
    sampleRate: Int = SileroVad.SAMPLE_RATE,
    val highPassHz: Double = DEFAULT_HIGH_PASS_HZ,
    val lowPassHz: Double? = DEFAULT_LOW_PASS_HZ,
) {
    private val highPass: Biquad? = if (highPassHz > 0.0 && highPassHz < sampleRate * 0.45) {
        Biquad.butterworthHighPass(sampleRate.toDouble(), highPassHz)
    } else {
        null
    }

    private val lowPass: Biquad? = if (lowPassHz != null && lowPassHz > 0.0 && lowPassHz < sampleRate * 0.45) {
        Biquad.butterworthLowPass(sampleRate.toDouble(), lowPassHz)
    } else {
        null
    }

    fun processSample(sample: Float): Float {
        if (!sample.isFinite()) {
            reset()
            return 0f
        }
        var value = sample.toDouble()
        if (highPass != null) value = highPass.process(value)
        if (lowPass != null) value = lowPass.process(value)
        return if (value.isFinite()) value.toFloat() else {
            reset()
            0f
        }
    }

    fun processInPlace(buffer: FloatArray, count: Int = buffer.size) {
        val limit = count.coerceIn(0, buffer.size)
        for (i in 0 until limit) {
            buffer[i] = processSample(buffer[i])
        }
    }

    fun reset() {
        highPass?.reset()
        lowPass?.reset()
    }

    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(input: Double): Double {
            val output = b0 * input + z1
            z1 = b1 * input - a1 * output + z2
            z2 = b2 * input - a2 * output
            return output
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        companion object {
            private val BUTTERWORTH_Q = 1.0 / sqrt(2.0)

            fun butterworthHighPass(sampleRate: Double, cutoffHz: Double): Biquad {
                val omega = 2.0 * PI * cutoffHz / sampleRate
                val sinW = sin(omega)
                val cosW = cos(omega)
                val alpha = sinW / (2.0 * BUTTERWORTH_Q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 + cosW) * 0.5) / a0,
                    b1 = (-(1.0 + cosW)) / a0,
                    b2 = ((1.0 + cosW) * 0.5) / a0,
                    a1 = (-2.0 * cosW) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }

            fun butterworthLowPass(sampleRate: Double, cutoffHz: Double): Biquad {
                val omega = 2.0 * PI * cutoffHz / sampleRate
                val sinW = sin(omega)
                val cosW = cos(omega)
                val alpha = sinW / (2.0 * BUTTERWORTH_Q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 - cosW) * 0.5) / a0,
                    b1 = (1.0 - cosW) / a0,
                    b2 = ((1.0 - cosW) * 0.5) / a0,
                    a1 = (-2.0 * cosW) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }
        }
    }

    companion object {
        const val DEFAULT_HIGH_PASS_HZ = 100.0
        val DEFAULT_LOW_PASS_HZ: Double? = null

        fun createDefault(): VocalBandFilter = VocalBandFilter()
    }
}
