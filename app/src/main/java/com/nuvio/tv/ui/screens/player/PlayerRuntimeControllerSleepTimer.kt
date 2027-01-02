package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun PlayerRuntimeController.setSleepTimerMode(mode: SleepTimerMode) {
    val now = SystemClock.elapsedRealtime()
    val next = PlayerSleepTimerPolicy.arm(mode, now, _uiState.value.isLive)
    sleepTimerSnapshot = next
    _uiState.update {
        it.copy(
            sleepTimerMode = next.mode,
            sleepTimerRemainingMs = next.remainingMs,
            showSleepTimerWarning = next.warningVisible,
            showSleepTimerDialog = false,
        )
    }
    sleepTimerJob?.cancel()
    if (!next.isArmed) {
        sleepTimerJob = null
        return
    }
    sleepTimerJob = scope.launch {
        while (sleepTimerSnapshot.isArmed) {
            delay(1_000L)
            val tickNow = SystemClock.elapsedRealtime()
            val updated = if (sleepTimerSnapshot.mode == SleepTimerMode.END_OF_EPISODE) {
                val timeline = _playbackTimeline.value
                val remainingEp = if (timeline.duration > 0L) {
                    (timeline.duration - timeline.currentPosition).coerceAtLeast(0L)
                } else null
                PlayerSleepTimerPolicy.evaluateEndOfEpisode(
                    snapshot = sleepTimerSnapshot,
                    remainingEpisodeMs = remainingEp,
                    playbackEnded = _uiState.value.playbackEnded,
                )
            } else {
                PlayerSleepTimerPolicy.evaluateTick(sleepTimerSnapshot, tickNow)
            }
            sleepTimerSnapshot = updated
            if (updated.expired) {
                triggerSleepTimerExpiry()
                break
            } else {
                _uiState.update {
                    it.copy(
                        sleepTimerMode = updated.mode,
                        sleepTimerRemainingMs = updated.remainingMs,
                        showSleepTimerWarning = updated.warningVisible,
                    )
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.extendSleepTimer15Min() {
    val now = SystemClock.elapsedRealtime()
    val extended = PlayerSleepTimerPolicy.extendBy15Min(sleepTimerSnapshot, now)
    sleepTimerSnapshot = extended
    if (extended.mode == SleepTimerMode.OFF) return
    _uiState.update {
        it.copy(
            sleepTimerMode = extended.mode,
            sleepTimerRemainingMs = extended.remainingMs,
            showSleepTimerWarning = false,
        )
    }
    if (sleepTimerJob?.isActive != true) {
        setSleepTimerMode(extended.mode)
    }
}

internal fun PlayerRuntimeController.cancelSleepTimer() {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    sleepTimerSnapshot = SleepTimerSnapshot()
    _uiState.update {
        it.copy(
            sleepTimerMode = SleepTimerMode.OFF,
            sleepTimerRemainingMs = null,
            showSleepTimerWarning = false,
        )
    }
}

internal fun PlayerRuntimeController.triggerSleepTimerExpiry() {
    sleepTimerJob?.cancel()
    sleepTimerJob = null
    sleepTimerSnapshot = SleepTimerSnapshot()
    if (isUsingMpvEngine()) {
        runCatching { mpvView?.setPaused(true) }
    } else {
        runCatching { _exoPlayer?.pause() }
    }
    _uiState.update {
        it.copy(
            isPlaying = false,
            sleepTimerMode = SleepTimerMode.OFF,
            sleepTimerRemainingMs = null,
            showSleepTimerWarning = false,
            showSleepTimerDialog = false,
            showOledPauseDimmer = false,
            pendingExitReason = PlayerExitReason.SleepTimer,
        )
    }
}

internal fun PlayerRuntimeController.hasBlockingModalForOledDimmer(state: PlayerUiState): Boolean =
    state.showAudioOverlay ||
        state.showSubtitleOverlay ||
        state.showSubtitleStylePanel ||
        state.showSubtitleTimingDialog ||
        state.showSubtitleDelayOverlay ||
        state.showSpeedDialog ||
        state.showDiscTitlesDialog ||
        state.showMoreDialog ||
        state.showEpisodesPanel ||
        state.showSourcesPanel ||
        state.showChaptersPanel ||
        state.showPartyPanel ||
        state.showStreamInfoOverlay ||
        state.showIptvChannelDrawer ||
        state.showSleepTimerDialog

internal fun PlayerRuntimeController.evaluateOledPauseDimmerState() {
    val state = _uiState.value
    val shouldArm = OledPauseDimmerPolicy.shouldArmDimmer(
        enabled = state.oledPauseDimmerEnabled,
        isPlaying = state.isPlaying,
        isBuffering = state.isBuffering,
        hasError = state.error != null,
        hasRenderedFirstFrame = hasRenderedFirstFrame,
        hasBlockingModalOpen = hasBlockingModalForOledDimmer(state),
    )
    if (!shouldArm) {
        oledPauseDimmerJob?.cancel()
        oledPauseDimmerJob = null
        oledDimmerArmedAtElapsedMs = null
        if (state.showOledPauseDimmer) {
            _uiState.update { it.copy(showOledPauseDimmer = false) }
        }
        return
    }
    if (state.showOledPauseDimmer || oledPauseDimmerJob?.isActive == true) return
    val armedAt = SystemClock.elapsedRealtime()
    oledDimmerArmedAtElapsedMs = armedAt
    oledPauseDimmerJob = scope.launch {
        delay(OledPauseDimmerPolicy.DEFAULT_TRIGGER_DELAY_MS)
        val latest = _uiState.value
        val elapsed = SystemClock.elapsedRealtime() - armedAt
        if (OledPauseDimmerPolicy.shouldActivateDimmer(
                enabled = latest.oledPauseDimmerEnabled,
                isPlaying = latest.isPlaying,
                isBuffering = latest.isBuffering,
                hasError = latest.error != null,
                hasRenderedFirstFrame = hasRenderedFirstFrame,
                hasBlockingModalOpen = hasBlockingModalForOledDimmer(latest),
                pausedElapsedMs = elapsed,
            )
        ) {
            _uiState.update { it.copy(showOledPauseDimmer = true) }
        }
    }
}

internal fun PlayerRuntimeController.wakeOledPauseDimmer() {
    oledPauseDimmerJob?.cancel()
    oledPauseDimmerJob = null
    oledDimmerArmedAtElapsedMs = null
    if (_uiState.value.showOledPauseDimmer) {
        _uiState.update { it.copy(showOledPauseDimmer = false) }
    }
    evaluateOledPauseDimmerState()
}
