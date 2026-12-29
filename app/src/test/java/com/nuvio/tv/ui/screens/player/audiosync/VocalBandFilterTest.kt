package com.nuvio.tv.ui.screens.player.audiosync

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocalBandFilterTest {

    private fun measureSteadyRms(filter: VocalBandFilter, freqHz: Double, sampleRate: Int = 16_000): Double {
        filter.reset()
        val total = 4_000
        val skip = 1_500
        var sumSq = 0.0
        var count = 0
        for (n in 0 until total) {
            val sample = sin(2.0 * PI * freqHz * n / sampleRate).toFloat()
            val out = filter.processSample(sample).toDouble()
            if (n >= skip) {
                sumSq += out * out
                count++
            }
        }
        return sqrt(sumSq / count)
    }

    @Test
    fun attenuatesSubBassAndHighFreqWhilePassingVocalBand() {
        val filter = VocalBandFilter.createDefault()
        val inputRms = 1.0 / sqrt(2.0)

        val bassGain = measureSteadyRms(filter, freqHz = 40.0) / inputRms
        val vocalGain = measureSteadyRms(filter, freqHz = 1_000.0) / inputRms
        val hissGain = measureSteadyRms(filter, freqHz = 7_000.0) / inputRms

        assertTrue("40 Hz bass should be strongly attenuated, got gain=$bassGain", bassGain < 0.20)
        assertTrue("1 kHz vocal band should stay near unity, got gain=$vocalGain", vocalGain in 0.85..1.05)
        assertTrue("7 kHz hiss should be attenuated, got gain=$hissGain", hissGain < 0.45)
    }

    @Test
    fun resetClearsStateAndHandlesNonFiniteSamplesSafely() {
        val fresh = VocalBandFilter.createDefault()
        val dirty = VocalBandFilter.createDefault()

        repeat(64) { dirty.processSample(0.9f) }
        assertEquals(0f, dirty.processSample(Float.NaN), 0f)
        repeat(16) { dirty.processSample(0.5f) }
        dirty.reset()

        val impulse = FloatArray(16) { if (it == 0) 1f else 0f }
        for (i in impulse.indices) {
            assertEquals(fresh.processSample(impulse[i]), dirty.processSample(impulse[i]), 1e-6f)
        }
    }
}
