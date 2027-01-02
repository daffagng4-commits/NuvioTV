package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.server.CompanionHubPlayerBridge
import com.nuvio.tv.core.server.HubActionResult
import com.nuvio.tv.core.server.HubRemoteState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal fun PlayerRuntimeController.createCompanionRemoteListener(): CompanionHubPlayerBridge.Listener =
    object : CompanionHubPlayerBridge.Listener {
        override fun currentState(): HubRemoteState {
            val state = _uiState.value
            return HubRemoteState(
                active = true,
                isLive = state.isLive || state.isIptvLiveSession,
                isPlaying = state.isPlaying,
                title = state.contentName?.takeIf { it.isNotBlank() } ?: state.title,
                subtitleDelayMs = state.subtitleDelayMs,
                hasQuickRecall = state.hasIptvQuickRecall,
            )
        }

        override fun onAction(action: String, deltaMs: Int?): HubActionResult {
            val state = _uiState.value
            val isLive = state.isLive || state.isIptvLiveSession
            return when (action) {
                "play_pause" -> {
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnPlayPause) }
                    HubActionResult(true, if (state.isPlaying) "Dijeda." else "Diputar.")
                }
                "seek_back_10" -> {
                    if (isLive) return HubActionResult(false, "Seek tidak tersedia untuk Live TV.")
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnSeekBy(-10_000L)) }
                    HubActionResult(true, "Mundur 10 detik.")
                }
                "seek_fwd_10" -> {
                    if (isLive) return HubActionResult(false, "Seek tidak tersedia untuk Live TV.")
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnSeekBy(10_000L)) }
                    HubActionResult(true, "Maju 10 detik.")
                }
                "sub_delay_delta" -> {
                    if (isLive) return HubActionResult(false, "Subtitle delay tidak tersedia untuk Live TV.")
                    val safeDelta = deltaMs ?: 0
                    scope.launch(Dispatchers.Main) {
                        if (safeDelta == 0) {
                            onEvent(PlayerEvent.OnResetSubtitleDelay(showOverlay = false))
                        } else {
                            onEvent(PlayerEvent.OnAdjustSubtitleDelay(deltaMs = safeDelta, showOverlay = false))
                        }
                    }
                    val msg = if (safeDelta == 0) "Delay subtitle direset." else {
                        val sign = if (safeDelta > 0) "+" else ""
                        "Delay subtitle ${sign}${safeDelta} ms."
                    }
                    HubActionResult(true, msg)
                }
                "switch_source_auto" -> {
                    if (isLive) return HubActionResult(false, "Ganti sumber hanya untuk VOD.")
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnSwitchFromStallPill) }
                    HubActionResult(true, "Mengganti sumber otomatis...")
                }
                "iptv_prev" -> {
                    if (!isLive) return HubActionResult(false, "Channel sebelumnya hanya untuk Live TV.")
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnZapIptvChannel(forward = false)) }
                    HubActionResult(true, "Channel sebelumnya.")
                }
                "iptv_next" -> {
                    if (!isLive) return HubActionResult(false, "Channel berikutnya hanya untuk Live TV.")
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnZapIptvChannel(forward = true)) }
                    HubActionResult(true, "Channel berikutnya.")
                }
                "iptv_recall" -> {
                    if (!isLive || !state.hasIptvQuickRecall) {
                        return HubActionResult(false, "Belum ada channel sebelumnya.")
                    }
                    scope.launch(Dispatchers.Main) { onEvent(PlayerEvent.OnRecallPreviousIptvChannel) }
                    HubActionResult(true, "Kembali ke channel sebelumnya.")
                }
                else -> HubActionResult(false, "Aksi remote tidak dikenal.")
            }
        }
    }
