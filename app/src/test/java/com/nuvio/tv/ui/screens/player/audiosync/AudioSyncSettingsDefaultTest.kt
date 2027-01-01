package com.nuvio.tv.ui.screens.player.audiosync

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSyncSettingsDefaultTest {
    @After
    fun restoreDefault() {
        AudioSyncSettings.installPersistence(
            load = { null },
            save = { _, _ -> },
            loadString = { null },
            saveString = { _, _ -> },
        )
    }

    @Test
    fun defaultsToEnabledWhenNoPreferenceIsStored() {
        AudioSyncSettings.installPersistence(
            load = { null },
            save = { _, _ -> },
            loadString = { null },
            saveString = { _, _ -> },
        )
        assertTrue(AudioSyncSettings.fallbackEnabled.value)
    }

    @Test
    fun preservesExplicitFalseWhenUserDisablesFallback() {
        AudioSyncSettings.installPersistence(
            load = { false },
            save = { _, _ -> },
            loadString = { null },
            saveString = { _, _ -> },
        )
        assertFalse(AudioSyncSettings.fallbackEnabled.value)
    }
}
