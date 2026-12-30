package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.NightMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioCalibrationAndPresetTest {

    @Test
    fun audioSoundPresetMappingsMatchContract() {
        assertEquals(NightMode.OFF, AudioSoundPreset.NORMAL.nightMode)
        assertEquals(0, AudioSoundPreset.NORMAL.centerMixLevelDb)

        assertEquals(NightMode.LIGHT, AudioSoundPreset.CLEAR_DIALOGUE.nightMode)
        assertEquals(4, AudioSoundPreset.CLEAR_DIALOGUE.centerMixLevelDb)

        assertEquals(NightMode.STRONG, AudioSoundPreset.NIGHT_MODE.nightMode)
        assertEquals(2, AudioSoundPreset.NIGHT_MODE.centerMixLevelDb)

        assertEquals(
            AudioSoundPreset.CLEAR_DIALOGUE,
            AudioSoundPreset.matchingPreset(NightMode.LIGHT, 4),
        )
        assertNull(AudioSoundPreset.matchingPreset(NightMode.MEDIUM, 7))
        assertEquals(AudioSoundPreset.NORMAL, AudioSoundPreset.nextPreset(null))
        assertEquals(AudioSoundPreset.CLEAR_DIALOGUE, AudioSoundPreset.nextPreset(AudioSoundPreset.NORMAL))
        assertEquals(AudioSoundPreset.NORMAL, AudioSoundPreset.nextPreset(AudioSoundPreset.NIGHT_MODE))
    }

    @Test
    fun avCalibrationOffsetClampsAndStepsBy25Ms() {
        assertEquals(-500, AvCalibrationPolicy.clampOffsetMs(-900))
        assertEquals(500, AvCalibrationPolicy.clampOffsetMs(900))
        assertEquals(125, AvCalibrationPolicy.clampOffsetMs(125))

        assertEquals(25, AvCalibrationPolicy.stepOffsetMs(0, 1))
        assertEquals(-25, AvCalibrationPolicy.stepOffsetMs(0, -1))
        assertEquals(500, AvCalibrationPolicy.stepOffsetMs(475, 4))
        assertEquals(-500, AvCalibrationPolicy.stepOffsetMs(-475, -4))

        assertEquals("+25 ms", AvCalibrationPolicy.formatOffsetMs(25))
        assertEquals("0 ms", AvCalibrationPolicy.formatOffsetMs(0))
        assertEquals("-50 ms", AvCalibrationPolicy.formatOffsetMs(-50))
    }

    @Test
    fun sineBeepPcmHasExpectedLengthAndEnergy() {
        val pcm = AvCalibrationPolicy.generateSineBeepPcm16(
            frequencyHz = 1_000,
            durationMs = 40,
            sampleRateHz = 48_000,
        )
        assertEquals(1_920, pcm.size)
        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("Expected audible sine pulse peak, got $peak", peak > 10_000)
        assertEquals(0, pcm.first().toInt())
        assertEquals(0, pcm.last().toInt())
    }
}
