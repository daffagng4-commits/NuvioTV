package com.nuvio.tv.ui.screens.player.audiosync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Latest published status of on-device audio subtitle sync. */
internal object SubtitleSyncStatus {
    private val _status = MutableStateFlow<AudioSyncStatus?>(null)
    val status: StateFlow<AudioSyncStatus?> = _status.asStateFlow()

    fun publish(status: AudioSyncStatus?) {
        _status.value = status
    }

    fun clear() {
        _status.value = null
    }
}
