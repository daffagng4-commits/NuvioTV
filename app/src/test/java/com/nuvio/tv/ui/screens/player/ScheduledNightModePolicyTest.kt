package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.NightMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledNightModePolicyTest {

    @Test
    fun handlesOvernightAndDaytimeWindows() {
        assertTrue(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 22, startHour = 22, endHour = 6))
        assertTrue(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 2, startHour = 22, endHour = 6))
        assertFalse(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 6, startHour = 22, endHour = 6))
        assertFalse(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 14, startHour = 22, endHour = 6))

        assertTrue(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 13, startHour = 13, endHour = 15))
        assertFalse(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 15, startHour = 13, endHour = 15))
        assertTrue(ScheduledNightModePolicy.isWithinNightWindow(currentHour = 9, startHour = 10, endHour = 10))
    }

    @Test
    fun overridesPresetOnlyDuringActiveScheduledWindow() {
        assertEquals(
            AudioSoundPreset.NIGHT_MODE.nightMode to AudioSoundPreset.NIGHT_MODE.centerMixLevelDb,
            ScheduledNightModePolicy.resolveEffectiveAudioPreset(
                userNightMode = NightMode.OFF,
                userCenterMixDb = 0,
                scheduledEnabled = true,
                startHour = 22,
                endHour = 6,
                currentHour = 23,
            ),
        )
        assertEquals(
            NightMode.OFF to 0,
            ScheduledNightModePolicy.resolveEffectiveAudioPreset(
                userNightMode = NightMode.OFF,
                userCenterMixDb = 0,
                scheduledEnabled = true,
                startHour = 22,
                endHour = 6,
                currentHour = 12,
            ),
        )
        assertEquals(
            NightMode.LIGHT to 4,
            ScheduledNightModePolicy.resolveEffectiveAudioPreset(
                userNightMode = NightMode.LIGHT,
                userCenterMixDb = 4,
                scheduledEnabled = false,
                startHour = 22,
                endHour = 6,
                currentHour = 23,
            ),
        )
    }
}
