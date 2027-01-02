package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.iptv.XtreamAccountStore
import com.nuvio.tv.core.iptv.XtreamChannelPreferencesStore
import com.nuvio.tv.core.iptv.XtreamLiveChannel
import com.nuvio.tv.core.iptv.XtreamUrlBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun PlayerRuntimeController.isIptvLivePlayback(): Boolean =
    LivePlaybackUiPolicy.isLiveContentType(contentType) && IptvLiveSessionHolder.isActive()

internal fun PlayerRuntimeController.resetIptvReconnectState() {
    iptvReconnectJob?.cancel()
    iptvReconnectJob = null
    iptvReconnectAttempts = 0
}

internal fun PlayerRuntimeController.tryIptvLiveAutoReconnect(redactedError: String): Boolean {
    val decision = IptvLiveReconnectPolicy.evaluate(
        isIptvLiveSession = isIptvLivePlayback(),
        attemptsSoFar = iptvReconnectAttempts,
        currentStreamUrl = currentStreamUrl,
        isUserPaused = userPausedManually,
        isInBackground = isInBackground,
    )
    if (!decision.shouldRetry) return false

    iptvReconnectAttempts = decision.attemptNumber
    val nextUrl = IptvLiveReconnectPolicy.buildNextUrl(currentStreamUrl, decision)
    Log.w(
        PlayerRuntimeController.TAG,
        "IPTV_LIVE_RECONNECT: attempt=${decision.attemptNumber}/${decision.maxAttempts} " +
            "delayMs=${decision.delayMs} formatFallback=${decision.fallbackTargetFormat?.extension ?: "none"} " +
            "url=${XtreamUrlBuilder.redactForLog(nextUrl)} err=${XtreamUrlBuilder.redactForLog(redactedError)}",
    )
    setLoadingStatus(
        phase = "iptv_reconnect",
        message = context.getString(
            R.string.player_iptv_reconnecting,
            decision.attemptNumber,
            decision.maxAttempts,
        ),
        showOverlay = true,
    )
    _uiState.update { it.copy(error = null, isBuffering = true) }

    iptvReconnectJob?.cancel()
    iptvReconnectJob = scope.launch {
        delay(decision.delayMs)
        currentStreamUrl = nextUrl
        currentStreamMimeType = IptvLiveStartupPolicy.resolveZeroProbeMimeType(nextUrl)
        releasePlayer(flushPlaybackState = false)
        reinitializeCurrentStream(startPaused = false)
    }
    return true
}

internal fun PlayerRuntimeController.showIptvLiveOsdForCurrentChannel() {
    if (!isIptvLivePlayback()) return
    val session = IptvLiveSessionHolder.activeSession() ?: return
    val channel = session.currentChannel ?: return
    iptvInitialOsdShownForStreamId = channel.streamId

    val detectedHeight = currentVideoHeight?.takeIf { it > 0 }
    val detectedFps = _uiState.value.detectedFrameRate.takeIf { it > 1f }
    _uiState.update {
        it.copy(
            showIptvLiveOsd = true,
            iptvOsdChannelName = channel.name,
            iptvOsdChannelNumber = channel.num,
            iptvOsdChannelLogo = channel.streamIcon,
            iptvOsdCategoryName = session.categoryName,
            iptvOsdVideoHeight = detectedHeight,
            iptvOsdVideoFps = detectedFps,
            iptvOsdShortEpg = com.nuvio.tv.core.iptv.XtreamShortEpgSummary(),
        )
    }

    iptvOsdHideJob?.cancel()
    iptvOsdHideJob = scope.launch {
        delay(4_000L)
        _uiState.update { it.copy(showIptvLiveOsd = false) }
    }

    iptvShortEpgJob?.cancel()
    val repo = xtreamRepository ?: return
    val streamId = channel.streamId
    iptvShortEpgJob = scope.launch {
        val summary = repo.getShortEpg(streamId = streamId, limit = 2)
        if (_uiState.value.currentIptvStreamId == streamId && !summary.isEmpty) {
            _uiState.update { it.copy(iptvOsdShortEpg = summary) }
        }
    }
}

internal fun PlayerRuntimeController.applyIptvChannelSwitch(channel: XtreamLiveChannel) {
    val credentials = XtreamAccountStore.readCredentials(context) ?: return
    val nextUrl = runCatching {
        XtreamUrlBuilder.buildLiveStreamUrl(credentials, channel.streamId)
    }.getOrNull() ?: return

    recordIptvChannelRecentSafe(context, channel)
    resetIptvReconnectState()
    currentStreamUrl = nextUrl
    currentStreamMimeType = IptvLiveStartupPolicy.resolveZeroProbeMimeType(nextUrl)
    _uiState.update {
        it.copy(
            title = channel.name,
            contentName = channel.name,
            currentStreamName = channel.name,
            currentStreamUrl = nextUrl,
            error = null,
            isBuffering = true,
            showIptvChannelDrawer = false,
            currentIptvStreamId = channel.streamId,
            hasIptvChannelZapping = IptvLiveSessionHolder.canZap(),
            iptvPreviousChannelName = IptvLiveSessionHolder.previousChannel()?.name,
            hasIptvQuickRecall = IptvLiveSessionHolder.canRecallPrevious(),
            isIptvLiveSession = true,
            iptvOsdVideoHeight = null,
            iptvOsdVideoFps = null,
        )
    }
    showIptvLiveOsdForCurrentChannel()
    setLoadingStatus(
        phase = "iptv_zap",
        message = context.getString(R.string.player_iptv_switching_channel, channel.name),
        showOverlay = true,
    )
    releasePlayer(flushPlaybackState = false)
    reinitializeCurrentStream(startPaused = false)
}

internal fun PlayerRuntimeController.zapIptvChannel(forward: Boolean) {
    if (!isIptvLivePlayback()) return
    val nextChannel = IptvLiveSessionHolder.step(if (forward) 1 else -1) ?: return
    applyIptvChannelSwitch(nextChannel)
}

internal fun PlayerRuntimeController.switchIptvChannel(
    channel: XtreamLiveChannel,
    categoryId: String?,
    categoryName: String?,
    channels: List<XtreamLiveChannel>,
) {
    if (!isIptvLivePlayback()) return
    val target = IptvLiveSessionHolder.switchToChannel(
        channel = channel,
        updatedChannels = channels,
        categoryId = categoryId,
        categoryName = categoryName,
    )
    applyIptvChannelSwitch(target)
}

internal fun PlayerRuntimeController.recallPreviousIptvChannel() {
    if (!isIptvLivePlayback()) return
    val target = IptvLiveSessionHolder.recallPrevious() ?: return
    applyIptvChannelSwitch(target)
}

private fun recordIptvChannelRecentSafe(context: Context, channel: XtreamLiveChannel) {
    runCatching { XtreamChannelPreferencesStore.recordRecent(context, channel) }
}
