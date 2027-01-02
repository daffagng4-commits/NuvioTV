package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.iptv.XtreamAccountStore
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
            "delayMs=${decision.delayMs} tsFallback=${decision.switchToMpegTsFallback} " +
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
        currentStreamMimeType = PlayerMediaSourceFactory.inferMimeType(
            url = nextUrl,
            filename = null,
            responseHeaders = emptyMap(),
            declaredType = null,
        )
        releasePlayer(flushPlaybackState = false)
        reinitializeCurrentStream(startPaused = false)
    }
    return true
}

internal fun PlayerRuntimeController.zapIptvChannel(forward: Boolean) {
    if (!isIptvLivePlayback()) return
    val nextChannel = IptvLiveSessionHolder.step(if (forward) 1 else -1) ?: return
    val credentials = XtreamAccountStore.readCredentials(context) ?: return
    val nextUrl = runCatching {
        XtreamUrlBuilder.buildLiveStreamUrl(credentials, nextChannel.streamId)
    }.getOrNull() ?: return

    resetIptvReconnectState()
    currentStreamUrl = nextUrl
    currentStreamMimeType = PlayerMediaSourceFactory.inferMimeType(
        url = nextUrl,
        filename = null,
        responseHeaders = emptyMap(),
        declaredType = null,
    )
    _uiState.update {
        it.copy(
            title = nextChannel.name,
            contentName = nextChannel.name,
            currentStreamName = nextChannel.name,
            currentStreamUrl = nextUrl,
            error = null,
            isBuffering = true,
            hasIptvChannelZapping = IptvLiveSessionHolder.canZap(),
            isIptvLiveSession = true,
        )
    }
    setLoadingStatus(
        phase = "iptv_zap",
        message = context.getString(R.string.player_iptv_switching_channel, nextChannel.name),
        showOverlay = true,
    )
    releasePlayer(flushPlaybackState = false)
    reinitializeCurrentStream(startPaused = false)
}
