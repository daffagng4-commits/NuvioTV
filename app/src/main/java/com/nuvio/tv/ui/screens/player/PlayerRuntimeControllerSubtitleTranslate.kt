package com.nuvio.tv.ui.screens.player

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.player.subtranslate.EmbeddedCueGraceBuffer
import com.nuvio.tv.ui.screens.player.subtranslate.GeminiSubtitleTranslator
import com.nuvio.tv.ui.screens.player.subtranslate.HybridSubtitleTranslationCoordinator
import com.nuvio.tv.ui.screens.player.subtranslate.MlKitOnDeviceTranslator
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateCue
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslatePolicy
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateSettings
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateState
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateStatus
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateUiSnapshot
import java.io.File
import java.util.WeakHashMap

internal fun embeddedTrackTranslationKey(track: TrackInfo): String =
    "embedded:${track.index}:${track.trackId ?: track.language ?: track.name}"

private class PlayerSubtitleTranslateHost(
    private val controller: PlayerRuntimeController,
) {
    val mainHandler = Handler(Looper.getMainLooper())
    val graceBuffer = EmbeddedCueGraceBuffer<Cue>(graceMs = EmbeddedCueGraceBuffer.DEFAULT_GRACE_MS)
    val mlKitTranslator = MlKitOnDeviceTranslator(
        onModelDownloadStarted = {
            activeKey?.let { key ->
                SubtitleTranslateStatus.publish(
                    SubtitleTranslateUiSnapshot(
                        subtitleKey = key,
                        enabled = true,
                        state = SubtitleTranslateState.DownloadingModel,
                    ),
                )
            }
            mainHandler.post {
                Toast.makeText(
                    controller.context,
                    controller.context.getString(R.string.sub_translate_toast_downloading),
                    Toast.LENGTH_LONG,
                ).show()
            }
        },
        onModelDownloadCompleted = {
            mainHandler.post {
                Toast.makeText(
                    controller.context,
                    controller.context.getString(R.string.sub_translate_toast_model_ready),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
    )
    val geminiTranslator = GeminiSubtitleTranslator(
        apiKeyProvider = { SubtitleTranslateSettings.getGeminiApiKey() },
    )
    val coordinator = HybridSubtitleTranslationCoordinator(
        geminiTranslator = geminiTranslator,
        mlKitTranslator = mlKitTranslator,
        hasGeminiKey = { SubtitleTranslateSettings.hasGeminiApiKey.value },
        diskCacheDir = File(controller.context.cacheDir, "sub_translations"),
        onTranslationUpdated = {
            controller.onSubtitleTranslationBatchLanded()
        },
    )

    @Volatile
    var activeKey: String? = null

    @Volatile
    var activeLang: String? = null

    @Volatile
    var activeIsEmbedded: Boolean = false

    @Volatile
    var activeIsImageTrack: Boolean = false

    @Volatile
    var activeEnabled: Boolean = false

    @Volatile
    var manualOverrideEnabled: Boolean? = null

    @Volatile
    var pendingManualTranslateAfterSwitch: Boolean = false

    @Volatile
    var lastEmbeddedRawCues: List<Cue> = emptyList()

    fun release() {
        pendingManualTranslateAfterSwitch = false
        graceBuffer.reset()
        coordinator.cancelSession(clearStatus = true)
        mlKitTranslator.close()
    }
}

private val translateHosts = WeakHashMap<PlayerRuntimeController, PlayerSubtitleTranslateHost>()

private fun PlayerRuntimeController.translateHost(): PlayerSubtitleTranslateHost =
    synchronized(translateHosts) {
        translateHosts.getOrPut(this) { PlayerSubtitleTranslateHost(this) }
    }

private fun PlayerRuntimeController.resolveUserPreferredSubtitleLang(): String? {
    val style = currentPlayerSettingsForReport.subtitleStyle
    if (!style.isPreferredLanguageSystemDefault && style.preferredLanguage.isNotBlank()) {
        return style.preferredLanguage
    }
    return context.resources.configuration.locales.get(0)?.language
}

internal fun PlayerRuntimeController.onSidecarCuesReadyForTranslation(
    subtitleKey: String,
    sourceLang: String?,
    timedCues: List<CuesWithTiming>,
) {
    if (_playbackTimeline.value.isLive || LivePlaybackUiPolicy.isLiveContentType(contentType)) return
    SubtitleTranslateSettings.ensureLoaded(context)
    val host = translateHost()
    if (host.activeKey != subtitleKey) {
        host.manualOverrideEnabled = null
    }
    if (host.pendingManualTranslateAfterSwitch && !SubtitleTranslatePolicy.isIndonesianLanguage(sourceLang)) {
        host.pendingManualTranslateAfterSwitch = false
        host.manualOverrideEnabled = true
    }
    host.activeKey = subtitleKey
    host.activeLang = sourceLang
    host.activeIsEmbedded = false
    host.activeIsImageTrack = false
    host.lastEmbeddedRawCues = emptyList()

    val shouldRun = host.manualOverrideEnabled ?: SubtitleTranslatePolicy.shouldAutoTranslate(
        autoTranslateSettingOn = SubtitleTranslateSettings.autoTranslateEnabled.value,
        resolvedUserPreferredLang = resolveUserPreferredSubtitleLang(),
        activeTrackLang = sourceLang,
        isImageSubtitle = false,
    )
    host.activeEnabled = shouldRun && !SubtitleTranslatePolicy.isIndonesianLanguage(sourceLang)
    if (!host.activeEnabled) {
        host.coordinator.cancelSession(clearStatus = true)
        return
    }
    startSidecarTranslationWindow(host, subtitleKey, sourceLang, timedCues)
}

private fun PlayerRuntimeController.startSidecarTranslationWindow(
    host: PlayerSubtitleTranslateHost,
    subtitleKey: String,
    sourceLang: String?,
    timedCues: List<CuesWithTiming>,
) {
    val stripSdh = currentPlayerSettingsForReport.subtitleStyle.stripSdh
    val translateCues = ArrayList<SubtitleTranslateCue>(timedCues.size)
    timedCues.forEachIndexed { idx, entry ->
        val startMs = if (entry.startTimeUs != C.TIME_UNSET) entry.startTimeUs / 1_000L else 0L
        for (cue in entry.cues) {
            val sanitized = SubtitleMojibakeSanitizer.sanitizeCue(cue)
            val filteredText = if (stripSdh) {
                sanitized.text?.toString()?.let { SubtitleSdhFilter.filterPlainText(it) }
            } else {
                sanitized.text?.toString()
            }
            if (!filteredText.isNullOrBlank()) {
                translateCues += SubtitleTranslateCue(index = idx * 4 + translateCues.size, startMs = startMs, text = filteredText)
            }
        }
    }
    host.coordinator.startWindowedSession(
        scope = scope,
        subtitleKey = subtitleKey,
        sourceLanguage = sourceLang,
        cues = translateCues,
        initialPositionMs = currentPlaybackPositionMs() ?: 0L,
    )
}

internal fun PlayerRuntimeController.applySidecarCueTranslation(
    subtitleKey: String,
    cues: List<Cue>,
): List<Cue> {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return cues
    if (!host.activeEnabled || host.activeKey != subtitleKey) return cues
    var changed = false
    val result = ArrayList<Cue>(cues.size)
    for (cue in cues) {
        val rawText = cue.text?.toString()
        if (rawText.isNullOrBlank()) {
            result += cue
            continue
        }
        val translated = host.coordinator.lookup(subtitleKey, rawText)
        if (translated != null && translated != rawText) {
            result += cue.buildUpon().setText(translated).build()
            changed = true
        } else {
            result += cue
        }
    }
    return if (changed) result else cues
}

internal fun PlayerRuntimeController.subtitleTranslationRevision(): Long {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return 0L
    if (!host.activeEnabled) return 0L
    return host.coordinator.revision()
}

internal fun PlayerRuntimeController.onEmbeddedTrackSelectedForTranslation(track: TrackInfo?) {
    if (_playbackTimeline.value.isLive || LivePlaybackUiPolicy.isLiveContentType(contentType)) return
    SubtitleTranslateSettings.ensureLoaded(context)
    val host = translateHost()
    host.graceBuffer.reset()
    host.coordinator.cancelSession(clearStatus = true)
    host.lastEmbeddedRawCues = emptyList()
    if (track == null) {
        host.activeKey = null
        host.activeLang = null
        host.activeEnabled = false
        host.activeIsEmbedded = false
        host.activeIsImageTrack = false
        host.manualOverrideEnabled = null
        return
    }
    val key = embeddedTrackTranslationKey(track)
    val isImage = SubtitleTranslatePolicy.isImageSubtitleCodec(track.codec)
    if (host.activeKey != key) {
        host.manualOverrideEnabled = null
    }
    if (host.pendingManualTranslateAfterSwitch && !isImage && !SubtitleTranslatePolicy.isIndonesianLanguage(track.language)) {
        host.pendingManualTranslateAfterSwitch = false
        host.manualOverrideEnabled = true
    }
    host.activeKey = key
    host.activeLang = track.language
    host.activeIsEmbedded = true
    host.activeIsImageTrack = isImage
    val shouldRun = host.manualOverrideEnabled ?: SubtitleTranslatePolicy.shouldAutoTranslate(
        autoTranslateSettingOn = SubtitleTranslateSettings.autoTranslateEnabled.value,
        resolvedUserPreferredLang = resolveUserPreferredSubtitleLang(),
        activeTrackLang = track.language,
        isImageSubtitle = isImage,
    )
    host.activeEnabled = shouldRun && !isImage && !SubtitleTranslatePolicy.isIndonesianLanguage(track.language)
    if (host.activeEnabled) {
        val engine = if (SubtitleTranslateSettings.hasGeminiApiKey.value) {
            com.nuvio.tv.ui.screens.player.subtranslate.TranslateEngineKind.GEMINI
        } else {
            host.mlKitTranslator.probeModelDownloadedAsync(scope, track.language)
            com.nuvio.tv.ui.screens.player.subtranslate.TranslateEngineKind.ML_KIT
        }
        SubtitleTranslateStatus.publish(
            SubtitleTranslateUiSnapshot(
                subtitleKey = key,
                enabled = true,
                state = SubtitleTranslateState.ActiveLive(
                    engine = engine,
                    translatedLines = 0,
                ),
            ),
        )
    }
}

internal fun PlayerRuntimeController.interceptEmbeddedCuesForTranslation(cues: List<Cue>): List<Cue> {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return cues
    if (!host.activeIsEmbedded || !host.activeEnabled) return cues
    val key = host.activeKey ?: return cues
    host.lastEmbeddedRawCues = cues
    if (cues.isEmpty()) return cues

    val hasBitmapOnly = cues.any { it.bitmap != null && it.text.isNullOrBlank() }
    if (hasBitmapOnly) {
        SubtitleTranslateStatus.publish(
            SubtitleTranslateUiSnapshot(
                subtitleKey = key,
                enabled = true,
                state = SubtitleTranslateState.Unavailable("PGS gambar tidak bisa diterjemahkan"),
            ),
        )
        return cues
    }

    val isReadyForGrace = SubtitleTranslateSettings.hasGeminiApiKey.value ||
        host.mlKitTranslator.isModelReady(host.activeLang)
    return host.graceBuffer.onIncomingCues(
        cues = cues,
        isReadyForGrace = isReadyForGrace,
        extractText = { it.text?.toString() },
        lookupCached = { raw -> host.coordinator.lookup(key, raw) },
        buildWithText = { cue, translated -> cue.buildUpon().setText(translated).build() },
        requestTranslation = { raw -> host.coordinator.translateLiveText(scope, key, host.activeLang, raw) },
        scheduleFallback = { delayMs, fire ->
            val runnable = Runnable { fire() }
            host.mainHandler.postDelayed(runnable, delayMs)
            object : EmbeddedCueGraceBuffer.TimerHandle {
                override fun cancel() {
                    host.mainHandler.removeCallbacks(runnable)
                }
            }
        },
        onRenderCues = { rendered ->
            host.mainHandler.post {
                exoSubtitleViewRef?.get()?.setCues(rendered)
            }
        },
    )
}

internal fun PlayerRuntimeController.toggleManualSubtitleTranslation() {
    SubtitleTranslateSettings.ensureLoaded(context)
    val state = _uiState.value
    val addon = state.selectedAddonSubtitle
    val internalTrack = if (addon == null && state.selectedSubtitleTrackIndex >= 0) {
        state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)
    } else {
        null
    }
    val key = addon?.url ?: internalTrack?.let(::embeddedTrackTranslationKey) ?: return
    val lang = addon?.lang ?: internalTrack?.language
    if (SubtitleTranslatePolicy.isIndonesianLanguage(lang)) return

    val host = translateHost()
    val isImage = internalTrack != null && SubtitleTranslatePolicy.isImageSubtitleCodec(internalTrack.codec)
    if (isImage) {
        val bridgeTarget = com.nuvio.tv.ui.screens.player.subtranslate.PgsTextTranslationBridge.findBridgeTarget(
            sourceLanguage = internalTrack.language,
            embeddedTracks = state.subtitleTracks,
            addonSubtitles = state.addonSubtitles,
            streamHint = currentSubtitleStreamHint(),
        )
        when (bridgeTarget) {
            is com.nuvio.tv.ui.screens.player.subtranslate.PgsBridgeTarget.EmbeddedTextTrack -> {
                host.pendingManualTranslateAfterSwitch = true
                showShortInfoToast(com.nuvio.tv.R.string.sub_translate_pgs_bridged_toast)
                selectSubtitleTrack(bridgeTarget.index)
            }
            is com.nuvio.tv.ui.screens.player.subtranslate.PgsBridgeTarget.AddonTextSubtitle -> {
                host.pendingManualTranslateAfterSwitch = true
                showShortInfoToast(com.nuvio.tv.R.string.sub_translate_pgs_bridged_toast)
                selectAddonSubtitle(bridgeTarget.subtitle)
            }
            com.nuvio.tv.ui.screens.player.subtranslate.PgsBridgeTarget.None -> {
                host.pendingManualTranslateAfterSwitch = false
                SubtitleTranslateStatus.publish(
                    SubtitleTranslateUiSnapshot(
                        subtitleKey = key,
                        enabled = true,
                        state = SubtitleTranslateState.Unavailable(
                            context.getString(com.nuvio.tv.R.string.sub_translate_pgs_no_text_available),
                        ),
                    ),
                )
            }
        }
        return
    }

    val nextEnabled = !(host.activeKey == key && host.activeEnabled)
    host.activeKey = key
    host.activeLang = lang
    host.activeIsEmbedded = addon == null
    host.activeIsImageTrack = false
    host.manualOverrideEnabled = nextEnabled
    host.activeEnabled = nextEnabled

    if (!nextEnabled) {
        host.graceBuffer.reset()
        host.coordinator.cancelSession(clearStatus = false)
        SubtitleTranslateStatus.publish(
            SubtitleTranslateUiSnapshot(
                subtitleKey = key,
                enabled = false,
                state = SubtitleTranslateState.Idle,
            ),
        )
        if (addon != null && activeSidecarSubtitleKey == addon.url) {
            lastSidecarCueSignature = null
            renderSidecarCuesAtCurrentPosition()
        } else if (host.activeIsEmbedded && host.lastEmbeddedRawCues.isNotEmpty()) {
            host.mainHandler.post {
                exoSubtitleViewRef?.get()?.setCues(host.lastEmbeddedRawCues)
            }
        }
        return
    }

    host.coordinator.resetGeminiSessionState()
    if (addon != null && activeSidecarSubtitleKey == addon.url && sidecarTimedCues.isNotEmpty()) {
        startSidecarTranslationWindow(host, addon.url, addon.lang, sidecarTimedCues)
    } else if (host.activeIsEmbedded && host.lastEmbeddedRawCues.isNotEmpty()) {
        host.lastEmbeddedRawCues.forEach { cue ->
            cue.text?.toString()?.takeIf { it.isNotBlank() }?.let { raw ->
                host.coordinator.translateLiveText(scope, key, lang, raw)
            }
        }
    }
}

internal fun PlayerRuntimeController.notifySubtitleTranslationSeek(positionMs: Long) {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return
    if (host.activeEnabled) {
        host.coordinator.onPositionOrSeek(positionMs)
    }
}

internal fun PlayerRuntimeController.stopSubtitleTranslationSession(clearStatus: Boolean = true) {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return
    host.pendingManualTranslateAfterSwitch = false
    host.activeEnabled = false
    host.graceBuffer.reset()
    host.lastEmbeddedRawCues = emptyList()
    host.coordinator.cancelSession(clearStatus = clearStatus)
}

internal fun PlayerRuntimeController.releaseSubtitleTranslation() {
    val host = synchronized(translateHosts) { translateHosts.remove(this) } ?: return
    host.release()
}

internal fun PlayerRuntimeController.onPreparedSidecarSubtitleCommittedForTranslation(
    expectedCurrentUrl: String,
    newUrl: String,
    newLang: String?,
    timedCues: List<CuesWithTiming>,
) {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return
    val resolvedLang = newLang?.takeIf { it.isNotBlank() } ?: host.activeLang
    when (
        SidecarTranslateKeySyncPolicy.decideOnCommittedSidecar(
            activeIsEmbedded = host.activeIsEmbedded,
            activeEnabled = host.activeEnabled,
            activeKey = host.activeKey,
            expectedCurrentUrl = expectedCurrentUrl,
            newUrl = newUrl,
            resolvedSourceLang = resolvedLang,
        )
    ) {
        SidecarTranslateKeySyncPolicy.KeySyncAction.KEEP_EXISTING_SESSION -> Unit
        SidecarTranslateKeySyncPolicy.KeySyncAction.DISABLE_TARGET_INDONESIAN -> {
            host.activeKey = newUrl
            host.activeLang = resolvedLang
            host.activeEnabled = false
            host.manualOverrideEnabled = null
            host.coordinator.cancelSession(clearStatus = true)
        }
        SidecarTranslateKeySyncPolicy.KeySyncAction.RESTART_WITH_NEW_KEY -> {
            host.activeKey = newUrl
            host.activeLang = resolvedLang
            if (Looper.myLooper() == Looper.getMainLooper()) {
                startSidecarTranslationWindow(host, newUrl, resolvedLang, timedCues)
            } else {
                host.mainHandler.post {
                    if (host.activeEnabled && host.activeKey == newUrl) {
                        startSidecarTranslationWindow(host, newUrl, resolvedLang, timedCues)
                    }
                }
            }
        }
        SidecarTranslateKeySyncPolicy.KeySyncAction.IGNORE -> {
            if (!host.activeIsEmbedded && host.activeKey == expectedCurrentUrl && newUrl != expectedCurrentUrl) {
                host.activeKey = newUrl
                host.activeLang = resolvedLang
            }
        }
    }
}

private fun PlayerRuntimeController.onSubtitleTranslationBatchLanded() {
    val host = synchronized(translateHosts) { translateHosts[this] } ?: return
    if (!host.activeEnabled) return
    if (!host.activeIsEmbedded) {
        host.mainHandler.post {
            if (!host.activeEnabled) return@post
            if (!host.activeIsEmbedded && activeSidecarSubtitleKey == host.activeKey) {
                lastSidecarCueSignature = null
                renderSidecarCuesAtCurrentPosition()
            }
        }
    } else if (host.activeIsEmbedded) {
        val key = host.activeKey ?: return
        host.graceBuffer.onTranslationAvailable(
            extractText = { it.text?.toString() },
            lookupCached = { raw -> host.coordinator.lookup(key, raw) },
            buildWithText = { cue, translated -> cue.buildUpon().setText(translated).build() },
            onRenderCues = { updated ->
                host.mainHandler.post {
                    exoSubtitleViewRef?.get()?.setCues(updated)
                }
            },
        )
    }
}
