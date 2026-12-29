package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.player.audiosync.AudioSamplingMode
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncPlatform
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncSettings
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences

/** Audio Sync-owned settings rows; keeps Audio Sync state out of NuvioTV PlayerSettingsDataStore. */
@Composable
internal fun audioSyncSettingsItems(enabled: Boolean) {
    val context = LocalContext.current
    AudioSyncPlatform.ensureInitialized(context)
    val autoSyncOn by AutoSyncPreferences.enabled.collectAsStateWithLifecycle()
    val fallbackOn by AudioSyncSettings.fallbackEnabled.collectAsStateWithLifecycle()
    val sampling by AudioSyncSettings.samplingMode.collectAsStateWithLifecycle()

    SettingsToggleRow(
        title = stringResource(R.string.audio_sync_setting_title),
        subtitle = stringResource(R.string.audio_sync_setting_description),
        checked = fallbackOn,
        onToggle = { AudioSyncSettings.setFallbackEnabled(!fallbackOn) },
        enabled = enabled && autoSyncOn,
    )

    // Audio sampling only matters while both Auto Sync and Audio Sync are on.
    if (autoSyncOn && fallbackOn) {
        SliderSettingsItem(
            title = stringResource(R.string.audio_sync_sampling_title),
            subtitle = stringResource(R.string.audio_sync_sampling_description),
            values = listOf(0, 1, 2),
            selected = sampling.ordinal,
            valueText = when (sampling) {
                AudioSamplingMode.OFF -> stringResource(R.string.audio_sync_sampling_off)
                AudioSamplingMode.LOW -> stringResource(R.string.audio_sync_sampling_low)
                AudioSamplingMode.HIGH -> stringResource(R.string.audio_sync_sampling_high)
            },
            onValueChange = { idx ->
                AudioSyncSettings.setSamplingMode(
                    AudioSamplingMode.entries.getOrElse(idx) { AudioSamplingMode.LOW }
                )
            },
            enabled = enabled,
        )
    }
}
