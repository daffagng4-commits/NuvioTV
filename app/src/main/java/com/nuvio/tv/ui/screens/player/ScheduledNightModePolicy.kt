package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.NightMode

internal object ScheduledNightModePolicy {
    fun isWithinNightWindow(
        currentHour: Int,
        startHour: Int,
        endHour: Int,
    ): Boolean {
        val hour = currentHour.coerceIn(0, 23)
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(0, 23)
        return when {
            start == end -> true
            start < end -> hour in start until end
            else -> hour >= start || hour < end
        }
    }

    fun resolveEffectiveAudioPreset(
        userNightMode: NightMode,
        userCenterMixDb: Int,
        scheduledEnabled: Boolean,
        startHour: Int,
        endHour: Int,
        currentHour: Int,
    ): Pair<NightMode, Int> {
        if (!scheduledEnabled) return userNightMode to userCenterMixDb
        return if (isWithinNightWindow(currentHour, startHour, endHour)) {
            AudioSoundPreset.NIGHT_MODE.nightMode to AudioSoundPreset.NIGHT_MODE.centerMixLevelDb
        } else {
            userNightMode to userCenterMixDb
        }
    }
}
