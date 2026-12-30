package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.ExtractorsFactory
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFailureFallbackAction
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallbackRegistry
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncPlatform
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncSettings
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncStatus
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncTaps
import com.nuvio.tv.ui.screens.player.audiosync.AutoSyncToastDeduplicator
import com.nuvio.tv.ui.screens.player.audiosync.AutoSyncToastKind
import com.nuvio.tv.ui.screens.player.audiosync.AutoSyncToastPolicy
import com.nuvio.tv.ui.screens.player.audiosync.EmbeddedTrackRef
import com.nuvio.tv.ui.screens.player.audiosync.SecondaryFallbackAction
import com.nuvio.tv.ui.screens.player.audiosync.SecondaryFallbackTracker
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncDiagnosticsFormatter
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncPhase
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncStatus
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncUiSnapshot
import com.nuvio.tv.ui.screens.player.audiosync.decideAudioSyncFailureFallback
import com.nuvio.tv.ui.screens.player.audiosync.decideSecondaryFallback
import com.nuvio.tv.ui.screens.player.audiosync.prioritizeRetimableSubtitles
import com.nuvio.tv.ui.screens.player.audiosync.shouldTakeOverWithAudio
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncCandidateScope
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncExtractorsFactory
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncLibassSubtitles
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncResolvedTimeline
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCandidate
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleTextRetimer
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import com.nuvio.tv.ui.screens.player.autosync.CrossAddonReferenceBridge
import com.nuvio.tv.ui.screens.player.autosync.EmbeddedSubtitleTimelineLoader
import com.nuvio.tv.ui.screens.player.autosync.applyAutoSyncSidecarTimeline
import com.nuvio.tv.ui.screens.player.autosync.maxAlignmentShiftMs
import com.nuvio.tv.ui.screens.player.autosync.replaceAutoSyncSidecarSubtitle
import com.nuvio.tv.ui.screens.player.autosync.searchAfterSelectedFailed
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Thin TV adapter around the feature-owned Mobile AutoSync V2 pipeline. */
private val autoSyncToastHandler = Handler(Looper.getMainLooper())

private fun PlayerRuntimeController.showAutoSyncToast(
    message: String,
    duration: Int = Toast.LENGTH_SHORT,
) {
    autoSyncToastHandler.post {
        Toast.makeText(context, message, duration).show()
    }
}
/**
 * Wraps Nuvio's extractors so AutoSync can observe embedded subtitle timing (output is forwarded
 * unchanged), and starts AutoSync's embedded subtitle index download while the stream opens.
 */
internal fun PlayerRuntimeController.autoSyncExtractorsFactory(
    delegate: ExtractorsFactory,
    url: String,
    headers: Map<String, String>,
): ExtractorsFactory {
    AutoSyncPreferences.ensureLoaded(context)
    if (!AutoSyncPreferences.isEnabled(context)) return delegate
    val factory = AudioSyncTaps.wrapExtractors(
        AutoSyncExtractorsFactory(delegate = delegate, sourceKey = url),
        url,
    )
    prefetchAutoSyncIndex(url, headers)
    return factory
}

/**
 * Starts the embedded subtitle index download while the stream opens, so a later AutoSync run
 * finds it cached or joins the in-flight load instead of starting when a subtitle is selected.
 */
internal fun PlayerRuntimeController.prefetchAutoSyncIndex(
    url: String,
    headers: Map<String, String>,
) {
    AutoSyncPreferences.ensureLoaded(context)
    if (!AutoSyncPreferences.isEnabled(context)) return
    EmbeddedSubtitleTimelineLoader.prefetch(scope, url, headers)
}

/** The user picked [subtitle]: check only that subtitle, never swap in another one. */
internal fun PlayerRuntimeController.runSelectedAutomaticSubtitleSync(subtitle: Subtitle) =
    maybeRunAutomaticSubtitleSync(subtitle, AutoSyncCandidateScope.SELECTED_ONLY)

internal fun PlayerRuntimeController.cancelAutomaticSubtitleSync() {
    automaticSubtitleSyncJob?.cancel()
    automaticSubtitleSyncJob = null
    AudioSyncFallbackRegistry.stop(this, restoreOriginalOnMpv = false, clearUiSnapshot = false)
}

internal fun PlayerRuntimeController.maybeRunAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope = AutoSyncCandidateScope.STARTUP_SEARCH,
    bypassStartupClaim: Boolean = false,
    onSidecarEmptyOrFailed: (() -> Unit)? = null,
) {
    AutoSyncPreferences.ensureLoaded(context)
    if (!AutoSyncPreferences.isEnabled(context)) return
    if (selectedSubtitle.lang.isBlank()) return
    if (!currentStreamUrl.startsWith("http://", ignoreCase = true) &&
        !currentStreamUrl.startsWith("https://", ignoreCase = true)
    ) {
        return
    }
    if (
        candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH &&
        !bypassStartupClaim &&
        !AutoSyncPreferences.claimStartupRun(hashCode(), currentStreamUrl)
    ) {
        return
    }
    if (isUsingMpvEngine()) {
        runMpvAutomaticSubtitleSync(selectedSubtitle, candidateScope)
        return
    }

    val player = _exoPlayer ?: return
    AudioSyncPlatform.ensureInitialized(context)
    val useLibass = requestedUseLibassByUser || activePlayerUsesLibass

    // ASS/SSA stays on libass's own path so its styling is kept; the result is applied there.
    if (useLibass && isLibassAddonSubtitle(selectedSubtitle)) {
        runLibassAutomaticSubtitleSync(
            selectedSubtitle = selectedSubtitle,
            candidateScope = candidateScope,
            onSidecarEmptyOrFailed = onSidecarEmptyOrFailed,
        )
        return
    }

    if (!canAttachAddonSubtitleViaSidecar(selectedSubtitle)) {
        cancelAutomaticSubtitleSync()
        return
    }

    cancelAutomaticSubtitleSync()

    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val candidatesAtStart = prioritizeRetimableSubtitles(
        (_uiState.value.addonSubtitles + selectedSubtitle)
            .distinctBy { it.url },
    )
    val candidateByUrl = candidatesAtStart.associateBy { it.url }

    // One download feeds both the sidecar renderer and the analysis. It completes with null
    // on failure or cancellation so neither side can wait on it forever.
    val selectedBodyDeferred = CompletableDeferred<String?>()
    val started = startSidecarAddonSubtitle(
        subtitle = selectedSubtitle,
        rawBodyLoader = {
            selectedBodyDeferred.await()
                ?: throw IllegalStateException("Subtitle body unavailable")
        },
        onEmptyOrFailed = onSidecarEmptyOrFailed,
    )
    if (!started) {
        return
    }

    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .build()

    val audioSyncFallback = createAndArmAudioSyncFallback(
        player = player,
        sourceUrlAtStart = sourceUrlAtStart,
        sourceHeadersAtStart = sourceHeadersAtStart,
        selectedSubtitle = selectedSubtitle,
        candidatesAtStart = candidatesAtStart,
        candidateByUrl = candidateByUrl,
        candidateScope = candidateScope,
    )

    SubtitleSyncStatus.publishUiSnapshot(
        SubtitleSyncUiSnapshot(
            subtitleUrl = selectedUrl,
            engineLabel = "ExoPlayer",
            phase = SubtitleSyncPhase.CheckingRef,
            detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                engineLabel = "ExoPlayer",
                refOutcome = null,
                note = "memeriksa sub referensi",
            ),
        ),
    )

    var pendingSecondaryFallback: Subtitle? = null

    automaticSubtitleSyncJob = scope.launch {
        launch {
            val body = try {
                AutomaticSubtitleSync.downloadSubtitleBody(
                    url = selectedUrl,
                    headers = selectedSubtitle.headers.orEmpty(),
                    languageHint = selectedSubtitle.lang,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 subtitle download failed", error)
                null
            }
            selectedBodyDeferred.complete(body)
        }
        // The user can switch to a built-in track, turn subtitles off or open another stream while
        // this runs; the fallbacks below must then leave their choice alone.
        fun stillRelevant(): Boolean =
            currentStreamUrl == sourceUrlAtStart &&
                _uiState.value.selectedAddonSubtitle?.url == selectedUrl

        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 start scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            suspend fun search(withAlternatives: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedSubtitle.headers.orEmpty(),
                selectedSubtitleBodyDeferred = selectedBodyDeferred,
                preferredLanguage = selectedSubtitle.lang,
                alternativeSubtitles = if (withAlternatives) {
                    candidatesAtStart.map { it.toAutoSyncCandidate() }
                } else {
                    emptyList()
                },
                alternativeSubtitlesProvider = if (withAlternatives) {
                    {
                        rankAddonSubtitlesForStream(
                            prioritizeRetimableSubtitles(_uiState.value.addonSubtitles),
                            currentSubtitleStreamHint(),
                        ).map { it.toAutoSyncCandidate() }
                    }
                } else {
                    null
                },
                onReferenceReady = {},
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
            )
            var resolved = search(
                withAlternatives = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH,
            )
            if (
                resolved == null && stillRelevant() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                resolved = search(withAlternatives = true)
            }

            if (resolved == null && stillRelevant()) {
                val bridgeResolved = tryCrossAddonReferenceBridge(
                    selectedSubtitle = selectedSubtitle,
                    selectedBodyDeferred = selectedBodyDeferred,
                    analysisOutcome = analysisOutcome,
                )
                if (bridgeResolved != null) {
                    resolved = bridgeResolved
                }
            }

            if (resolved == null) {
                if (!stillRelevant()) return@launch
                if (candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH &&
                    (analysisOutcome == AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE ||
                        analysisOutcome == AutoSyncAnalysisOutcome.NO_FIT) &&
                    onSidecarEmptyOrFailed != null &&
                    selectedUrl !in StartupAddonSubtitleFailoverTracker.failedUrls(this@maybeRunAutomaticSubtitleSync, sourceUrlAtStart)
                ) {
                    audioSyncFallback?.disarm()
                    onSidecarEmptyOrFailed.invoke()
                    return@launch
                }
                if (activeSidecarSubtitleKey == null &&
                    selectedUrl !in StartupAddonSubtitleFailoverTracker.failedUrls(this@maybeRunAutomaticSubtitleSync, sourceUrlAtStart)
                ) {
                    startSidecarAddonSubtitle(selectedSubtitle, onEmptyOrFailed = onSidecarEmptyOrFailed)
                }
                if (shouldTakeOverWithAudio(analysisOutcome) &&
                    audioSyncFallback?.takeOver(selectedUrl, refOutcome = analysisOutcome) == true
                ) {
                    emitDedupedAutoSyncToast(
                        streamUrl = sourceUrlAtStart,
                        subtitleUrl = selectedUrl,
                        kind = AutoSyncToastKind.AUDIO_TAKEOVER,
                    )
                    if (candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH) {
                        val (status, snapshot) = kotlinx.coroutines.flow.combine(
                            SubtitleSyncStatus.status,
                            SubtitleSyncStatus.uiSnapshot,
                        ) { nextStatus, nextSnapshot -> nextStatus to nextSnapshot }
                            .first { (next, nextSnapshot) ->
                                !stillRelevant() ||
                                    next == AudioSyncStatus.Failed ||
                                    next == null ||
                                    next is AudioSyncStatus.Synced ||
                                    next is AudioSyncStatus.Adjusted ||
                                    (nextSnapshot?.subtitleUrl == selectedUrl &&
                                        nextSnapshot.phase is SubtitleSyncPhase.AudioNoSignal)
                            }
                        val audioNoSignal = snapshot?.subtitleUrl == selectedUrl &&
                            snapshot.phase is SubtitleSyncPhase.AudioNoSignal
                        val audioSyncExhausted = status == AudioSyncStatus.Failed || (
                            status == null &&
                                AutoSyncPreferences.enabled.value &&
                                AudioSyncSettings.fallbackEnabled.value &&
                                (currentSidecarGenerationFor(selectedUrl) == null || sidecarTimedCues.isEmpty())
                            )
                        if (stillRelevant()) {
                            when (
                                decideAudioSyncFailureFallback(
                                    isStartupSearch = true,
                                    audioFailed = audioSyncExhausted,
                                    audioNoSignal = audioNoSignal,
                                    hasPrimaryFailoverCallback = onSidecarEmptyOrFailed != null,
                                    selectedUrlAlreadyFailed = selectedUrl in StartupAddonSubtitleFailoverTracker.failedUrls(
                                        this@maybeRunAutomaticSubtitleSync,
                                        sourceUrlAtStart,
                                    ),
                                    secondaryAlreadyAttempted = SecondaryFallbackTracker.hasAttempted(
                                        this@maybeRunAutomaticSubtitleSync,
                                        sourceUrlAtStart,
                                    ),
                                )
                            ) {
                                AudioSyncFailureFallbackAction.TRY_NEXT_PRIMARY_ADDON -> {
                                    Log.i(
                                        PlayerRuntimeController.TAG,
                                        "AUTO_SYNC audio failed/no-signal -> trying next primary addon subtitle"
                                    )
                                    audioSyncFallback.disarm()
                                    onSidecarEmptyOrFailed?.invoke()
                                }
                                AudioSyncFailureFallbackAction.TRY_SECONDARY_LANGUAGE -> {
                                    trySecondaryLanguageFallback(
                                        sourceUrlAtStart = sourceUrlAtStart,
                                        expectedCurrentSubtitleUrl = selectedUrl,
                                        primaryLang = selectedSubtitle.lang,
                                        candidateScope = candidateScope,
                                        onDisarmAudioSync = { audioSyncFallback.disarm() },
                                        onAddonFallback = { pendingSecondaryFallback = it },
                                    )
                                }
                                AudioSyncFailureFallbackAction.NONE -> Unit
                            }
                        }
                    }
                    return@launch
                }
                audioSyncFallback?.disarm()
                publishFailureOrDisabledSnapshot(
                    subtitleUrl = selectedUrl,
                    engineLabel = "ExoPlayer",
                    analysisOutcome = analysisOutcome,
                    engineIsMpv = false,
                )
                val handled = trySecondaryLanguageFallback(
                    sourceUrlAtStart = sourceUrlAtStart,
                    expectedCurrentSubtitleUrl = selectedUrl,
                    primaryLang = selectedSubtitle.lang,
                    candidateScope = candidateScope,
                    onAddonFallback = { pendingSecondaryFallback = it },
                )
                if (!handled && stillRelevant()) {
                    val toastKind = AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                        outcome = analysisOutcome,
                        engineIsMpv = false,
                        audioSyncEnabled = AudioSyncSettings.fallbackEnabled.value,
                        tookOverWithAudio = false,
                    )
                    toastKind?.let {
                        emitDedupedAutoSyncToast(
                            streamUrl = sourceUrlAtStart,
                            subtitleUrl = selectedUrl,
                            kind = it,
                        )
                    }
                }
                return@launch
            }

            if (currentStreamUrl != sourceUrlAtStart) return@launch
            val activeSubtitleUrl = _uiState.value.selectedAddonSubtitle?.url
            if (activeSubtitleUrl != selectedUrl && activeSubtitleUrl != resolved.subtitleUrl) {
                return@launch
            }
            audioSyncFallback?.disarm()

            val chosenSubtitle = candidateByUrl[resolved.subtitleUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == resolved.subtitleUrl }
                ?: selectedSubtitle.takeIf { it.url == resolved.subtitleUrl }
                ?: return@launch

            // A confident match whose whole-film correction is within the user's tolerance keeps
            // the selected subtitle's original timing instead of retiming it.
            val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
            val withinToleranceMs = toleranceMs.takeIf {
                it > 0 &&
                    resolved.subtitleUrl == selectedUrl &&
                    resolved.timeline.maxAlignmentShiftMs() <= it
            }
            val applied = when {
                withinToleranceMs != null -> activeSidecarSubtitleKey == selectedUrl
                resolved.subtitleUrl == selectedUrl -> {
                    applyAutoSyncSidecarTimeline(
                        sidecar = this@maybeRunAutomaticSubtitleSync,
                        url = selectedUrl,
                        timeline = resolved.timeline,
                    )
                }
                activeSidecarSubtitleKey == null &&
                    startSidecarAddonSubtitle(
                        subtitle = chosenSubtitle,
                        rawBodyLoader = resolved.subtitleBody?.let { body ->
                            suspend { body }
                        },
                    ) -> {
                    applyAutoSyncSidecarTimeline(
                        sidecar = this@maybeRunAutomaticSubtitleSync,
                        url = resolved.subtitleUrl,
                        timeline = resolved.timeline,
                    )
                }
                else -> {
                    replaceAutoSyncSidecarSubtitle(
                        sidecar = this@maybeRunAutomaticSubtitleSync,
                        expectedCurrentUrl = selectedUrl,
                        url = resolved.subtitleUrl,
                        headers = resolved.subtitleHeaders,
                        rawBody = resolved.subtitleBody,
                        useLibass = useLibass,
                        timeline = resolved.timeline,
                    )
                }
            }

            if (!applied) {
                if (!stillRelevant()) return@launch
                if (activeSidecarSubtitleKey == null &&
                    selectedUrl !in StartupAddonSubtitleFailoverTracker.failedUrls(this@maybeRunAutomaticSubtitleSync, sourceUrlAtStart)
                ) {
                    startSidecarAddonSubtitle(selectedSubtitle, onEmptyOrFailed = onSidecarEmptyOrFailed)
                }
                return@launch
            }

            if (chosenSubtitle.url != selectedUrl) {
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = chosenSubtitle,
                        selectedSubtitleTrackIndex = -1,
                    )
                }
                rememberAddonSubtitleSelection(chosenSubtitle)
            }
            if (!resolved.reused) setSubtitleDelayMs(targetMs = 0, showOverlay = false)
            AutoSyncSyncedSubtitle.mark(chosenSubtitle.url)
            val refOffsetMs = resolved.timeline.alignmentInterceptMs.toLong()
            val refSource = resolved.referenceSourceLabel
            SubtitleSyncStatus.publishUiSnapshot(
                SubtitleSyncUiSnapshot(
                    subtitleUrl = chosenSubtitle.url,
                    engineLabel = "ExoPlayer",
                    phase = SubtitleSyncPhase.SyncedByRef(refOffsetMs, sourceLabel = refSource),
                    detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                        engineLabel = "ExoPlayer",
                        refOutcome = null,
                        note = "cocok via ${refSource ?: "sub referensi"} (${SubtitleSyncDiagnosticsFormatter.formatOffsetMs(refOffsetMs)})",
                    ),
                ),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 failed", error)
            if (!stillRelevant()) return@launch
            audioSyncFallback?.disarm()
            if (activeSidecarSubtitleKey == null) {
                startSidecarAddonSubtitle(selectedSubtitle)
            }
        }
    }.also { job ->
        job.invokeOnCompletion { cause ->
            selectedBodyDeferred.complete(null)
            val fallbackSubtitle = pendingSecondaryFallback
            if (cause == null && fallbackSubtitle != null) {
                executeSecondaryAddonFallback(
                    sourceUrlAtStart = sourceUrlAtStart,
                    expectedCurrentSubtitleUrl = selectedUrl,
                    fallbackSubtitle = fallbackSubtitle,
                    candidateScope = candidateScope,
                )
            }
        }
    }
}

/**
 * mpv path. mpv exposes no embedded subtitle timing while it plays, so only the container's own
 * subtitle index can serve as the reference. The result is applied by loading a copy of the
 * subtitle whose timestamps are rewritten, which mpv shows in place of the original track.
 */
private fun PlayerRuntimeController.runMpvAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
) {
    cancelAutomaticSubtitleSync()

    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    val candidatesAtStart = prioritizeRetimableSubtitles(
        (_uiState.value.addonSubtitles + selectedSubtitle)
            .distinctBy { it.url },
    )
    val candidateByUrl = candidatesAtStart.associateBy { it.url }
    var pendingSecondaryFallback: Subtitle? = null

    SubtitleSyncStatus.publishUiSnapshot(
        SubtitleSyncUiSnapshot(
            subtitleUrl = selectedUrl,
            engineLabel = "MPV",
            phase = SubtitleSyncPhase.CheckingRef,
            detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                engineLabel = "MPV",
                refOutcome = null,
                note = "memeriksa sub referensi",
            ),
        ),
    )

    automaticSubtitleSyncJob = scope.launch {
        fun streamUnchanged(): Boolean =
            currentStreamUrl == sourceUrlAtStart && isUsingMpvEngine()

        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 mpv start scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            suspend fun search(withAlternatives: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedSubtitle.headers.orEmpty(),
                preferredLanguage = selectedSubtitle.lang,
                alternativeSubtitles = if (withAlternatives) {
                    candidatesAtStart.map { it.toAutoSyncCandidate() }
                } else {
                    emptyList()
                },
                alternativeSubtitlesProvider = if (withAlternatives) {
                    {
                        rankAddonSubtitlesForStream(
                            prioritizeRetimableSubtitles(_uiState.value.addonSubtitles),
                            currentSubtitleStreamHint(),
                        ).map { it.toAutoSyncCandidate() }
                    }
                } else {
                    null
                },
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
                allowLiveReference = false,
            )
            var resolved = search(
                withAlternatives = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH,
            )
            if (
                resolved == null && streamUnchanged() &&
                _uiState.value.selectedAddonSubtitle?.url == selectedUrl &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 mpv restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                resolved = search(withAlternatives = true)
            }

            if (resolved == null && streamUnchanged() && _uiState.value.selectedAddonSubtitle?.url == selectedUrl) {
                val bridgeResolved = tryCrossAddonReferenceBridge(
                    selectedSubtitle = selectedSubtitle,
                    selectedBodyDeferred = null,
                    analysisOutcome = analysisOutcome,
                )
                if (bridgeResolved != null) {
                    resolved = bridgeResolved
                }
            }

            // The plain selection loads the original file; let it land so it cannot replace
            // the synced copy afterwards.
            mpvAddonSubtitleSelectionJob?.join()
            if (!streamUnchanged()) return@launch
            val activeSubtitleUrl = _uiState.value.selectedAddonSubtitle?.url
            if (resolved == null) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 mpv no match outcome=$analysisOutcome")
                if (activeSubtitleUrl == selectedUrl) {
                    publishFailureOrDisabledSnapshot(
                        subtitleUrl = selectedUrl,
                        engineLabel = "MPV",
                        analysisOutcome = analysisOutcome,
                        engineIsMpv = true,
                    )
                    val handled = trySecondaryLanguageFallback(
                        sourceUrlAtStart = sourceUrlAtStart,
                        expectedCurrentSubtitleUrl = selectedUrl,
                        primaryLang = selectedSubtitle.lang,
                        candidateScope = candidateScope,
                        onAddonFallback = { pendingSecondaryFallback = it },
                    )
                    if (!handled && _uiState.value.selectedAddonSubtitle?.url == selectedUrl) {
                        val toastKind = AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                            outcome = analysisOutcome,
                            engineIsMpv = true,
                            audioSyncEnabled = AudioSyncSettings.fallbackEnabled.value,
                            tookOverWithAudio = false,
                        )
                        toastKind?.let {
                            emitDedupedAutoSyncToast(
                                streamUrl = sourceUrlAtStart,
                                subtitleUrl = selectedUrl,
                                kind = it,
                            )
                        }
                    }
                }
                return@launch
            }
            if (activeSubtitleUrl != selectedUrl && activeSubtitleUrl != resolved.subtitleUrl) {
                return@launch
            }

            val chosenSubtitle = candidateByUrl[resolved.subtitleUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == resolved.subtitleUrl }
                ?: return@launch

            // A confident match whose whole-film correction is within the user's tolerance keeps
            // the selected subtitle's original timing instead of retiming it.
            val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
            val withinTolerance = toleranceMs > 0 &&
                resolved.subtitleUrl == selectedUrl &&
                resolved.timeline.maxAlignmentShiftMs() <= toleranceMs
            if (!withinTolerance) {
                val path = writeMpvAutoSyncedSubtitle(chosenSubtitle, resolved)
                if (!streamUnchanged() || _uiState.value.selectedAddonSubtitle?.url != activeSubtitleUrl) {
                    return@launch
                }
                val wasPlaying = isPlaybackCurrentlyPlaying()
                val added = path != null && mpvView?.addAndSelectExternalSubtitle(
                    url = path,
                    title = buildAddonSubtitleTrackId(chosenSubtitle),
                    language = PlayerSubtitleUtils.normalizeLanguageCode(chosenSubtitle.lang),
                ) == true
                if (!added) {
                    return@launch
                }
                keepMpvPlayingIfNeeded(wasPlaying)
            }

            if (chosenSubtitle.url != selectedUrl) {
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = chosenSubtitle,
                        selectedSubtitleTrackIndex = -1,
                    )
                }
                rememberAddonSubtitleSelection(chosenSubtitle)
            }
            if (!withinTolerance) updateMpvAvailableTracks()
            if (!resolved.reused) setSubtitleDelayMs(targetMs = 0, showOverlay = false)
            AutoSyncSyncedSubtitle.mark(chosenSubtitle.url)
            val mpvRefOffsetMs = resolved.timeline.alignmentInterceptMs.toLong()
            val mpvRefSource = resolved.referenceSourceLabel
            SubtitleSyncStatus.publishUiSnapshot(
                SubtitleSyncUiSnapshot(
                    subtitleUrl = chosenSubtitle.url,
                    engineLabel = "MPV",
                    phase = SubtitleSyncPhase.SyncedByRef(mpvRefOffsetMs, sourceLabel = mpvRefSource),
                    detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                        engineLabel = "MPV",
                        refOutcome = null,
                        note = "cocok via ${mpvRefSource ?: "sub referensi"} (${SubtitleSyncDiagnosticsFormatter.formatOffsetMs(mpvRefOffsetMs)})",
                    ),
                ),
            )
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 mpv applied id=${chosenSubtitle.id} " +
                    "switched=${chosenSubtitle.url != selectedUrl} keptTiming=$withinTolerance " +
                    "source=${resolved.timeline.alignmentSource} " +
                    "scale=${resolved.timeline.alignmentScale} " +
                    "interceptMs=${resolved.timeline.alignmentInterceptMs.toLong()}",
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 mpv failed", error)
        }
    }.also { job ->
        job.invokeOnCompletion { cause ->
            val fallbackSubtitle = pendingSecondaryFallback
            if (cause == null && fallbackSubtitle != null) {
                executeSecondaryAddonFallback(
                    sourceUrlAtStart = sourceUrlAtStart,
                    expectedCurrentSubtitleUrl = selectedUrl,
                    fallbackSubtitle = fallbackSubtitle,
                    candidateScope = candidateScope,
                )
            }
        }
    }
}

private fun PlayerRuntimeController.isLibassAddonSubtitle(subtitle: Subtitle): Boolean =
    PlayerSubtitleUtils.mimeTypeFromUrl(subtitle.url) == MimeTypes.TEXT_SSA &&
        _exoPlayer?.getAssHandlerCompat() != null

/**
 * ExoPlayer path for ASS/SSA add-on subtitles drawn by libass. The analysis is the same as for the
 * sidecar renderer, while libass keeps showing the original. A confident result is applied by
 * loading a copy of the subtitle whose timestamps are rewritten into libass's track for it
 * ([AutoSyncLibassSubtitles]), so styling is kept and the media source is not reloaded.
 *
 * The startup search tries ASS/SSA candidates first, so the styling is kept whenever one fits.
 * Only when none does are the other formats tried, and a fitting SRT/VTT is shown by the sidecar
 * renderer: a synced subtitle without styling beats a styled one that is out of sync.
 */
private fun PlayerRuntimeController.runLibassAutomaticSubtitleSync(
    selectedSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
    onSidecarEmptyOrFailed: (() -> Unit)? = null,
) {
    cancelAutomaticSubtitleSync()
    val player = _exoPlayer ?: return

    val sourceUrlAtStart = currentStreamUrl
    val sourceHeadersAtStart = currentHeaders.toMap()
    val selectedUrl = selectedSubtitle.url
    fun Subtitle.isAss() = PlayerSubtitleUtils.mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA
    val candidatesAtStart = prioritizeRetimableSubtitles(
        (_uiState.value.addonSubtitles + selectedSubtitle)
            .distinctBy { it.url },
    )
    val candidateByUrl = candidatesAtStart.associateBy { it.url }
    val selectedBodyDeferred = CompletableDeferred<String?>()
    val audioSyncFallback = createAndArmAudioSyncFallback(
        player = player,
        sourceUrlAtStart = sourceUrlAtStart,
        sourceHeadersAtStart = sourceHeadersAtStart,
        selectedSubtitle = selectedSubtitle,
        candidatesAtStart = candidatesAtStart,
        candidateByUrl = candidateByUrl,
        candidateScope = candidateScope,
    )
    SubtitleSyncStatus.publishUiSnapshot(
        SubtitleSyncUiSnapshot(
            subtitleUrl = selectedUrl,
            engineLabel = "ExoPlayer+libass",
            phase = SubtitleSyncPhase.CheckingRef,
            detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                engineLabel = "ExoPlayer+libass",
                refOutcome = null,
                note = "memeriksa sub referensi",
            ),
        ),
    )
    var pendingSecondaryFallback: Subtitle? = null

    automaticSubtitleSyncJob = scope.launch {
        launch {
            val body = try {
                AutomaticSubtitleSync.downloadSubtitleBody(
                    url = selectedUrl,
                    headers = selectedSubtitle.headers.orEmpty(),
                    languageHint = selectedSubtitle.lang,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass subtitle download failed", error)
                null
            }
            selectedBodyDeferred.complete(body)
        }
        fun streamUnchanged(): Boolean =
            currentStreamUrl == sourceUrlAtStart && _exoPlayer === player && !isUsingMpvEngine()

        fun stillRelevant(): Boolean =
            streamUnchanged() && _uiState.value.selectedAddonSubtitle?.url == selectedUrl

        try {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 libass start scope=${candidateScope.name} " +
                    "lang=${selectedSubtitle.lang} candidates=${candidatesAtStart.size}",
            )
            var analysisOutcome: AutoSyncAnalysisOutcome? = null
            var startupSearch = candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH
            suspend fun search(ass: Boolean) = AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = sourceUrlAtStart,
                sourceHeaders = sourceHeadersAtStart,
                selectedSubtitleUrl = selectedUrl,
                selectedSubtitleHeaders = selectedSubtitle.headers.orEmpty(),
                selectedSubtitleBodyDeferred = selectedBodyDeferred,
                preferredLanguage = selectedSubtitle.lang,
                alternativeSubtitles = if (startupSearch) {
                    candidatesAtStart.filter { it.isAss() == ass }.map { it.toAutoSyncCandidate() }
                } else {
                    emptyList()
                },
                alternativeSubtitlesProvider = if (startupSearch) {
                    {
                        prioritizeRetimableSubtitles(
                            _uiState.value.addonSubtitles.filter { it.isAss() == ass },
                        ).map { it.toAutoSyncCandidate() }
                    }
                } else {
                    null
                },
                onAnalysisOutcome = { outcome -> analysisOutcome = outcome },
            )
            var resolved = search(ass = true)
            if (
                resolved == null && stillRelevant() &&
                candidateScope.searchAfterSelectedFailed(analysisOutcome)
            ) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SYNC_V2 libass restored subtitle did not fit (outcome=$analysisOutcome), searching alternatives",
                )
                startupSearch = true
                resolved = search(ass = true)
            }
            // No ASS/SSA fits: try the other formats, unless the video has nothing to compare with.
            if (
                resolved == null && startupSearch && streamUnchanged() &&
                analysisOutcome != AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS &&
                analysisOutcome != AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE &&
                _uiState.value.addonSubtitles.any { !it.isAss() }
            ) {
                resolved = search(ass = false)
            }

            if (resolved == null && stillRelevant()) {
                val bridgeResolved = tryCrossAddonReferenceBridge(
                    selectedSubtitle = selectedSubtitle,
                    selectedBodyDeferred = selectedBodyDeferred,
                    analysisOutcome = analysisOutcome,
                )
                if (bridgeResolved != null) {
                    resolved = bridgeResolved
                }
            }

            if (!streamUnchanged()) return@launch
            val activeSubtitleUrl = _uiState.value.selectedAddonSubtitle?.url
            if (resolved == null) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass no match outcome=$analysisOutcome")
                if (activeSubtitleUrl == selectedUrl) {
                    if (candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH &&
                        (analysisOutcome == AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE ||
                            analysisOutcome == AutoSyncAnalysisOutcome.NO_FIT) &&
                        onSidecarEmptyOrFailed != null &&
                        selectedUrl !in StartupAddonSubtitleFailoverTracker.failedUrls(this@runLibassAutomaticSubtitleSync, sourceUrlAtStart)
                    ) {
                        audioSyncFallback?.disarm()
                        onSidecarEmptyOrFailed.invoke()
                        return@launch
                    }
                    val assHandler = player.getAssHandlerCompat()
                    if (stillRelevant() &&
                        assHandler != null &&
                        shouldTakeOverWithAudio(analysisOutcome) &&
                        audioSyncFallback != null
                    ) {
                        val rawBody = selectedBodyDeferred.await()
                            ?: runCatching {
                                downloadSubtitleBody(selectedUrl, selectedSubtitle.lang, selectedSubtitle.headers)
                            }.getOrNull()
                        val sanitizedBody = rawBody?.let { SubtitleMojibakeSanitizer.sanitize(it).toString() }
                        val parsedCues = if (!sanitizedBody.isNullOrBlank()) {
                            withContext(Dispatchers.Default) {
                                parseSidecarTimedCuesRobust(sanitizedBody, selectedUrl).cues
                            }
                        } else {
                            emptyList()
                        }
                        if (stillRelevant() &&
                            !sanitizedBody.isNullOrBlank() &&
                            audioSyncFallback.takeOverLibass(
                                url = selectedUrl,
                                trackId = buildAddonSubtitleTrackId(selectedSubtitle),
                                assHandler = assHandler,
                                rawAssBody = sanitizedBody,
                                cues = parsedCues,
                                refOutcome = analysisOutcome,
                            )
                        ) {
                            emitDedupedAutoSyncToast(
                                streamUrl = sourceUrlAtStart,
                                subtitleUrl = selectedUrl,
                                kind = AutoSyncToastKind.AUDIO_TAKEOVER,
                            )
                            if (candidateScope == AutoSyncCandidateScope.STARTUP_SEARCH) {
                                val (status, snapshot) = kotlinx.coroutines.flow.combine(
                                    SubtitleSyncStatus.status,
                                    SubtitleSyncStatus.uiSnapshot,
                                ) { nextStatus, nextSnapshot -> nextStatus to nextSnapshot }
                                    .first { (next, nextSnapshot) ->
                                        !stillRelevant() ||
                                            next == AudioSyncStatus.Failed ||
                                            next == null ||
                                            next is AudioSyncStatus.Synced ||
                                            next is AudioSyncStatus.Adjusted ||
                                            (nextSnapshot?.subtitleUrl == selectedUrl &&
                                                nextSnapshot.phase is SubtitleSyncPhase.AudioNoSignal)
                                    }
                                val audioNoSignal = snapshot?.subtitleUrl == selectedUrl &&
                                    snapshot.phase is SubtitleSyncPhase.AudioNoSignal
                                if (stillRelevant()) {
                                    when (
                                        decideAudioSyncFailureFallback(
                                            isStartupSearch = true,
                                            audioFailed = status == AudioSyncStatus.Failed,
                                            audioNoSignal = audioNoSignal,
                                            hasPrimaryFailoverCallback = onSidecarEmptyOrFailed != null,
                                            selectedUrlAlreadyFailed = selectedUrl in StartupAddonSubtitleFailoverTracker.failedUrls(
                                                this@runLibassAutomaticSubtitleSync,
                                                sourceUrlAtStart,
                                            ),
                                            secondaryAlreadyAttempted = SecondaryFallbackTracker.hasAttempted(
                                                this@runLibassAutomaticSubtitleSync,
                                                sourceUrlAtStart,
                                            ),
                                        )
                                    ) {
                                        AudioSyncFailureFallbackAction.TRY_NEXT_PRIMARY_ADDON -> {
                                            Log.i(
                                                PlayerRuntimeController.TAG,
                                                "AUTO_SYNC libass audio failed/no-signal -> trying next primary addon subtitle"
                                            )
                                            audioSyncFallback.disarm()
                                            onSidecarEmptyOrFailed?.invoke()
                                        }
                                        AudioSyncFailureFallbackAction.TRY_SECONDARY_LANGUAGE -> {
                                            trySecondaryLanguageFallback(
                                                sourceUrlAtStart = sourceUrlAtStart,
                                                expectedCurrentSubtitleUrl = selectedUrl,
                                                primaryLang = selectedSubtitle.lang,
                                                candidateScope = candidateScope,
                                                onDisarmAudioSync = { audioSyncFallback.disarm() },
                                                onAddonFallback = { pendingSecondaryFallback = it },
                                            )
                                        }
                                        AudioSyncFailureFallbackAction.NONE -> Unit
                                    }
                                }
                            }
                            return@launch
                        }
                    }
                    audioSyncFallback?.disarm()
                    publishFailureOrDisabledSnapshot(
                        subtitleUrl = selectedUrl,
                        engineLabel = "ExoPlayer+libass",
                        analysisOutcome = analysisOutcome,
                        engineIsMpv = false,
                    )
                    val handled = trySecondaryLanguageFallback(
                        sourceUrlAtStart = sourceUrlAtStart,
                        expectedCurrentSubtitleUrl = selectedUrl,
                        primaryLang = selectedSubtitle.lang,
                        candidateScope = candidateScope,
                        onAddonFallback = { pendingSecondaryFallback = it },
                    )
                    if (!handled && _uiState.value.selectedAddonSubtitle?.url == selectedUrl) {
                        val toastKind = AutoSyncToastPolicy.decideFailureOrTakeoverToast(
                            outcome = analysisOutcome,
                            engineIsMpv = false,
                            audioSyncEnabled = AudioSyncSettings.fallbackEnabled.value,
                            tookOverWithAudio = false,
                        )
                        toastKind?.let {
                            emitDedupedAutoSyncToast(
                                streamUrl = sourceUrlAtStart,
                                subtitleUrl = selectedUrl,
                                kind = it,
                            )
                        }
                    }
                }
                return@launch
            }
            if (activeSubtitleUrl != selectedUrl && activeSubtitleUrl != resolved.subtitleUrl) {
                return@launch
            }
            audioSyncFallback?.disarm()

            val chosenSubtitle = candidateByUrl[resolved.subtitleUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == resolved.subtitleUrl }
                ?: return@launch

            // A confident match whose whole-film correction is within the user's tolerance keeps
            // the selected subtitle's original timing instead of retiming it.
            val toleranceMs = AutoSyncPreferences.syncToleranceMs.value
            val withinTolerance = toleranceMs > 0 &&
                resolved.subtitleUrl == selectedUrl &&
                resolved.timeline.maxAlignmentShiftMs() <= toleranceMs
            val applied = withinTolerance || applyLibassAutoSyncResult(
                player = player,
                selectedSubtitle = selectedSubtitle,
                chosenSubtitle = chosenSubtitle,
                resolved = resolved,
                stillApplicable = {
                    streamUnchanged() &&
                        _uiState.value.selectedAddonSubtitle?.url.let {
                            it == selectedUrl || it == chosenSubtitle.url
                        }
                },
            )
            if (!applied) {
                return@launch
            }

            if (chosenSubtitle.url != selectedUrl) {
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = chosenSubtitle,
                        selectedSubtitleTrackIndex = -1,
                    )
                }
                rememberAddonSubtitleSelection(chosenSubtitle)
            }
            if (!resolved.reused) setSubtitleDelayMs(targetMs = 0, showOverlay = false)
            AutoSyncSyncedSubtitle.mark(chosenSubtitle.url)
            val libassOffsetMs = resolved.timeline.alignmentInterceptMs.toLong()
            val libassEngine = if (chosenSubtitle.isAss()) "ExoPlayer+libass" else "ExoPlayer"
            val libassRefSource = resolved.referenceSourceLabel
            SubtitleSyncStatus.publishUiSnapshot(
                SubtitleSyncUiSnapshot(
                    subtitleUrl = chosenSubtitle.url,
                    engineLabel = libassEngine,
                    phase = SubtitleSyncPhase.SyncedByRef(libassOffsetMs, sourceLabel = libassRefSource),
                    detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                        engineLabel = libassEngine,
                        refOutcome = null,
                        note = "cocok via ${libassRefSource ?: "sub referensi"} (${SubtitleSyncDiagnosticsFormatter.formatOffsetMs(libassOffsetMs)})",
                    ),
                ),
            )
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 libass applied id=${chosenSubtitle.id} " +
                    "switched=${chosenSubtitle.url != selectedUrl} keptTiming=$withinTolerance " +
                    "source=${resolved.timeline.alignmentSource} " +
                    "scale=${resolved.timeline.alignmentScale} " +
                    "interceptMs=${resolved.timeline.alignmentInterceptMs.toLong()}",
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "AUTO_SYNC_V2 libass failed", error)
            if (stillRelevant()) {
                audioSyncFallback?.disarm()
            }
        }
    }.also { job ->
        job.invokeOnCompletion { cause ->
            selectedBodyDeferred.complete(null)
            val fallbackSubtitle = pendingSecondaryFallback
            if (cause == null && fallbackSubtitle != null) {
                executeSecondaryAddonFallback(
                    sourceUrlAtStart = sourceUrlAtStart,
                    expectedCurrentSubtitleUrl = selectedUrl,
                    fallbackSubtitle = fallbackSubtitle,
                    candidateScope = candidateScope,
                )
            }
        }
    }
}

private suspend fun PlayerRuntimeController.tryCrossAddonReferenceBridge(
    selectedSubtitle: Subtitle,
    selectedBodyDeferred: CompletableDeferred<String?>?,
    analysisOutcome: AutoSyncAnalysisOutcome?,
): AutoSyncResolvedTimeline? {
    if (analysisOutcome != AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS &&
        analysisOutcome != AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE
    ) {
        return null
    }
    if (!AutoSyncPreferences.enabled.value) return null
    val selectedBody = selectedBodyDeferred?.await()
        ?: runCatching {
            downloadSubtitleBody(selectedSubtitle.url, selectedSubtitle.lang, selectedSubtitle.headers)
        }.getOrNull()
        ?: return null
    val durationMs = _exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
    val streamHint = listOfNotNull(
        currentFilename,
        _uiState.value.currentStreamName,
        currentStreamDescription,
        currentStreamUrl,
    ).filter { it.isNotBlank() }.joinToString(" ")
    val bridge = CrossAddonReferenceBridge.tryResolve(
        targetSubtitle = selectedSubtitle,
        targetBody = selectedBody,
        allAddonSubtitles = _uiState.value.addonSubtitles,
        streamHint = streamHint,
        videoDurationMs = durationMs,
        streamVideoHash = currentVideoHash,
    ) ?: return null
    val langTag = bridge.referenceLanguage.uppercase(java.util.Locale.ROOT)
    Log.d(
        PlayerRuntimeController.TAG,
        "AUTO_SYNC_V2 cross-addon bridge succeeded refLang=$langTag refId=${bridge.referenceSubtitle.id}",
    )
    return AutoSyncResolvedTimeline(
        subtitleUrl = selectedSubtitle.url,
        subtitleHeaders = selectedSubtitle.headers.orEmpty(),
        subtitleBody = selectedBody,
        timeline = bridge.timeline,
        referenceSourceLabel = "Bridge $langTag",
    )
}

private fun PlayerRuntimeController.createAndArmAudioSyncFallback(
    player: ExoPlayer,
    sourceUrlAtStart: String,
    sourceHeadersAtStart: Map<String, String>,
    selectedSubtitle: Subtitle,
    candidatesAtStart: List<Subtitle>,
    candidateByUrl: Map<String, Subtitle>,
    candidateScope: AutoSyncCandidateScope,
): AudioSyncFallback? {
    if (!AudioSyncSettings.fallbackEnabled.value) return null
    return AudioSyncFallbackRegistry.getOrCreate(
        owner = this,
        sourceUrl = sourceUrlAtStart,
        player = player,
    ) {
        AudioSyncFallback.forExoPlayer(
            context = context,
            scope = scope,
            player = player,
            sidecar = this,
            sourceUrl = sourceUrlAtStart,
            sourceHeaders = sourceHeadersAtStart,
            getSubtitleHeaders = { url ->
                _uiState.value.addonSubtitles.firstOrNull { it.url == url }?.headers
                    ?: _uiState.value.selectedAddonSubtitle?.takeIf { it.url == url }?.headers
                    ?: emptyMap()
            },
            onMimeTypeSelected = {},
            onSubtitleDelayChanged = { delayMs ->
                setSubtitleDelayMs(targetMs = delayMs, showOverlay = false)
            },
            getAppliedListener = { null },
        )
    }?.also { fallback ->
        val fallbackCandidates = if (candidateScope == AutoSyncCandidateScope.SELECTED_ONLY) {
            listOf(selectedSubtitle.toAutoSyncCandidate())
        } else {
            candidatesAtStart.map { it.toAutoSyncCandidate() }
        }
        fallback.setCandidates(fallbackCandidates)
        fallback.setAppliedListener { appliedUrl, _ ->
            if (currentStreamUrl != sourceUrlAtStart) return@setAppliedListener
            val currentSelectedUrl = _uiState.value.selectedAddonSubtitle?.url
            if (currentSelectedUrl == appliedUrl) return@setAppliedListener
            val chosenSubtitle = candidateByUrl[appliedUrl]
                ?: _uiState.value.addonSubtitles.firstOrNull { it.url == appliedUrl }
                ?: return@setAppliedListener
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = chosenSubtitle,
                    selectedSubtitleTrackIndex = -1,
                )
            }
            rememberAddonSubtitleSelection(chosenSubtitle)
            AutoSyncSyncedSubtitle.mark(chosenSubtitle.url)
        }
        fallback.setToastCallbacks(
            onSynced = { subUrl, offsetMs ->
                if (currentStreamUrl == sourceUrlAtStart &&
                    _uiState.value.selectedAddonSubtitle?.url == subUrl
                ) {
                    emitDedupedAutoSyncToast(
                        streamUrl = sourceUrlAtStart,
                        subtitleUrl = subUrl,
                        kind = AutoSyncToastKind.AUDIO_SYNCED,
                        offsetMs = offsetMs,
                    )
                }
            },
            onNoSignal = { subUrl ->
                if (currentStreamUrl == sourceUrlAtStart &&
                    _uiState.value.selectedAddonSubtitle?.url == subUrl
                ) {
                    emitDedupedAutoSyncToast(
                        streamUrl = sourceUrlAtStart,
                        subtitleUrl = subUrl,
                        kind = AutoSyncToastKind.AUDIO_NO_SIGNAL,
                    )
                }
            },
        )
        fallback.arm()
    }
}

private fun PlayerRuntimeController.publishFailureOrDisabledSnapshot(
    subtitleUrl: String,
    engineLabel: String,
    analysisOutcome: AutoSyncAnalysisOutcome?,
    engineIsMpv: Boolean,
) {
    val reasonCode = analysisOutcome?.name ?: "FAILED"
    val (phase, note) = when {
        analysisOutcome == AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE ->
            SubtitleSyncPhase.Failed("SUBTITLE_UNAVAILABLE") to "Subtitle gagal diunduh atau kosong"
        analysisOutcome == AutoSyncAnalysisOutcome.NO_FIT ->
            SubtitleSyncPhase.Failed("NO_FIT") to "Sub tidak cocok dengan versi film ini (mis. Theatrical vs Extended)"
        engineIsMpv ->
            SubtitleSyncPhase.Unsupported("MPV_NO_AUDIO_SYNC") to "Audio Sync hanya aktif di ExoPlayer"
        !AudioSyncSettings.fallbackEnabled.value ->
            SubtitleSyncPhase.Disabled to "Audio Sync nonaktif di Settings"
        else ->
            SubtitleSyncPhase.Failed(reasonCode) to "gagal ($reasonCode)"
    }
    SubtitleSyncStatus.publishUiSnapshot(
        SubtitleSyncUiSnapshot(
            subtitleUrl = subtitleUrl,
            engineLabel = engineLabel,
            phase = phase,
            detailLine = SubtitleSyncDiagnosticsFormatter.buildStaticDetailLine(
                engineLabel = engineLabel,
                refOutcome = analysisOutcome,
                note = note,
            ),
        ),
    )
}

private fun PlayerRuntimeController.emitDedupedAutoSyncToast(
    streamUrl: String,
    subtitleUrl: String,
    kind: AutoSyncToastKind,
    offsetMs: Long? = null,
) {
    if (!AutoSyncToastDeduplicator.shouldEmit(this, streamUrl, subtitleUrl, kind)) return
    val message = when (kind) {
        AutoSyncToastKind.AUDIO_TAKEOVER -> context.getString(R.string.audio_sync_toast_takeover)
        AutoSyncToastKind.MPV_UNSUPPORTED -> context.getString(R.string.audio_sync_toast_mpv_unsupported)
        AutoSyncToastKind.AUDIO_SYNC_OFF -> context.getString(R.string.audio_sync_toast_disabled)
        AutoSyncToastKind.NO_FIT -> context.getString(R.string.autosync_toast_no_fit)
        AutoSyncToastKind.SUBTITLE_UNAVAILABLE -> context.getString(R.string.autosync_toast_subtitle_unavailable)
        AutoSyncToastKind.AUDIO_SYNCED -> context.getString(
            R.string.audio_sync_toast_synced,
            SubtitleSyncDiagnosticsFormatter.formatOffsetMs(offsetMs ?: 0L),
        )
        AutoSyncToastKind.AUDIO_NO_SIGNAL -> context.getString(R.string.audio_sync_toast_no_signal)
    }
    showAutoSyncToast(message)
}

internal fun PlayerRuntimeController.tryStartupSecondarySubtitleFallback(
    streamUrlAtStart: String,
    failedPrimaryUrl: String,
    primaryLang: String,
): Boolean {
    var pendingAddon: Subtitle? = null
    val handled = trySecondaryLanguageFallback(
        sourceUrlAtStart = streamUrlAtStart,
        expectedCurrentSubtitleUrl = failedPrimaryUrl,
        primaryLang = primaryLang,
        candidateScope = AutoSyncCandidateScope.STARTUP_SEARCH,
        onAddonFallback = { pendingAddon = it },
    )
    pendingAddon?.let { secondarySub ->
        selectAddonSubtitle(secondarySub)
        maybeRunAutomaticSubtitleSync(secondarySub, AutoSyncCandidateScope.SELECTED_ONLY)
    }
    return handled
}

private fun PlayerRuntimeController.trySecondaryLanguageFallback(
    sourceUrlAtStart: String,
    expectedCurrentSubtitleUrl: String,
    primaryLang: String,
    candidateScope: AutoSyncCandidateScope,
    onDisarmAudioSync: (() -> Unit)? = null,
    onAddonFallback: (Subtitle) -> Unit,
): Boolean {
    if (currentStreamUrl != sourceUrlAtStart) return false
    if (_uiState.value.selectedAddonSubtitle?.url != expectedCurrentSubtitleUrl) return false

    val state = _uiState.value
    val action = decideSecondaryFallback(
        scope = candidateScope,
        primaryLang = primaryLang,
        secondaryLang = state.subtitleStyle.secondaryPreferredLanguage,
        embeddedTracks = state.subtitleTracks.map { track ->
            EmbeddedTrackRef(
                index = track.index,
                language = track.language,
                isForced = track.isForced,
            )
        },
        addonSubtitles = state.addonSubtitles,
        fallbackAlreadyAttempted = SecondaryFallbackTracker.hasAttempted(this, sourceUrlAtStart),
    )

    return when (action) {
        SecondaryFallbackAction.None -> false
        is SecondaryFallbackAction.SelectEmbeddedTrack -> {
            SecondaryFallbackTracker.markAttempted(this, sourceUrlAtStart)
            onDisarmAudioSync?.invoke()
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 secondary fallback: selecting embedded track index=${action.trackIndex}",
            )
            selectSubtitleTrack(action.trackIndex)
            true
        }
        is SecondaryFallbackAction.RunAddonSubtitle -> {
            SecondaryFallbackTracker.markAttempted(this, sourceUrlAtStart)
            onDisarmAudioSync?.invoke()
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SYNC_V2 secondary fallback: queued addon subtitle " +
                    "lang=${action.subtitle.lang} id=${action.subtitle.id}",
            )
            onAddonFallback(action.subtitle)
            true
        }
    }
}

private fun PlayerRuntimeController.executeSecondaryAddonFallback(
    sourceUrlAtStart: String,
    expectedCurrentSubtitleUrl: String,
    fallbackSubtitle: Subtitle,
    candidateScope: AutoSyncCandidateScope,
) {
    if (currentStreamUrl != sourceUrlAtStart) return
    if (_uiState.value.selectedAddonSubtitle?.url != expectedCurrentSubtitleUrl) return

    val useLibass = requestedUseLibassByUser || activePlayerUsesLibass
    if (isUsingMpvEngine() ||
        (useLibass && isLibassAddonSubtitle(fallbackSubtitle)) ||
        !canAttachAddonSubtitleViaSidecar(fallbackSubtitle)
    ) {
        selectAddonSubtitle(fallbackSubtitle)
    } else {
        _uiState.update {
            it.copy(
                selectedAddonSubtitle = fallbackSubtitle,
                selectedSubtitleTrackIndex = -1,
            )
        }
    }
    maybeRunAutomaticSubtitleSync(
        selectedSubtitle = fallbackSubtitle,
        candidateScope = candidateScope,
        bypassStartupClaim = true,
    )
}

/**
 * Applies [resolved] for the libass path. An ASS/SSA result is retimed as text and loaded into
 * libass's track, after Nuvio's own switch when AutoSync picked another ASS file. An SRT/VTT result
 * (no ASS/SSA fitted) is shown by the sidecar renderer and retimed there; if that fails, the
 * selected ASS subtitle is put back, so the viewer is never left without a subtitle.
 */
private suspend fun PlayerRuntimeController.applyLibassAutoSyncResult(
    player: ExoPlayer,
    selectedSubtitle: Subtitle,
    chosenSubtitle: Subtitle,
    resolved: AutoSyncResolvedTimeline,
    stillApplicable: () -> Boolean,
): Boolean {
    val selectedUrl = selectedSubtitle.url
    if (PlayerSubtitleUtils.mimeTypeFromUrl(chosenSubtitle.url) != MimeTypes.TEXT_SSA) {
        if (!canAttachAddonSubtitleViaSidecar(chosenSubtitle) || !stillApplicable()) return false
        disableSubtitles()
        pendingAddonSubtitleLanguage = null
        pendingAddonSubtitleTrackId = null
        pendingAudioSelectionAfterSubtitleRefresh = null
        val applied = startSidecarAddonSubtitle(
            subtitle = chosenSubtitle,
            rawBodyLoader = resolved.subtitleBody?.let { body -> suspend { body } },
        ) && applyAutoSyncSidecarTimeline(
            sidecar = this,
            url = chosenSubtitle.url,
            timeline = resolved.timeline,
        )
        if (!applied) {
            stopSidecarAddonSubtitle()
            selectAddonSubtitle(selectedSubtitle)
        }
        return applied
    }

    val assHandler = player.getAssHandlerCompat() ?: return false
    val body = resolved.subtitleBody
        ?: downloadSubtitleBody(chosenSubtitle.url, chosenSubtitle.lang, chosenSubtitle.headers)
    val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
        AutoSyncSubtitleTextRetimer.retime(
            body = SubtitleMojibakeSanitizer.sanitize(body).toString(),
            timeline = resolved.timeline,
        )
    } ?: return false
    if (!stillApplicable()) return false
    if (chosenSubtitle.url != selectedUrl) selectAddonSubtitle(chosenSubtitle)
    AutoSyncLibassSubtitles.apply(
        assHandler = assHandler,
        trackId = buildAddonSubtitleTrackId(chosenSubtitle),
        retimedText = retimed,
    )
    return true
}

/**
 * Writes [subtitle] with the AutoSync timeline applied next to the plain mpv subtitle cache, and
 * returns its path, or null when its format cannot be retimed. The name follows the content, so
 * mpv's `cached` sub-add reuses the track when the same result is applied again.
 */
private suspend fun PlayerRuntimeController.writeMpvAutoSyncedSubtitle(
    subtitle: Subtitle,
    resolved: AutoSyncResolvedTimeline,
): String? {
    val body = resolved.subtitleBody
        ?: downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
    val retimed = withContext(AutomaticSubtitleSync.autoSyncDispatcher) {
        AutoSyncSubtitleTextRetimer.retime(
            body = SubtitleMojibakeSanitizer.sanitize(body).toString(),
            timeline = resolved.timeline,
        )
    } ?: return null
    return withContext(Dispatchers.IO) {
        val cacheDir = File(context.cacheDir, "subtitles").also { it.mkdirs() }
        val prefix = "mpv_autosync_${Integer.toHexString(subtitle.id.hashCode())}_"
        val extension = when {
            retimed.trimStart().startsWith("WEBVTT") -> "vtt"
            retimed.contains("[Events]", ignoreCase = true) -> "ass"
            else -> "srt"
        }
        val file = File(cacheDir, "$prefix${Integer.toHexString(retimed.hashCode())}.$extension")
        cacheDir.listFiles { candidate -> candidate.name.startsWith(prefix) && candidate != file }
            ?.forEach { it.delete() }
        file.writeText(retimed, Charsets.UTF_8)
        file.absolutePath
    }
}

private fun Subtitle.toAutoSyncCandidate() = AutoSyncSubtitleCandidate(
    url = url,
    language = lang,
    name = addonName.ifBlank { id },
)

/**
 * The one AutoSync result worth telling the viewer: the subtitle was checked against this video's
 * own subtitles and does not fit them, so it stays out of sync with this release, and another
 * stream may fit it. Any other failure is technical or inconclusive and stays silent; the viewer
 * can still adjust the timing by hand.
 */
private fun Context.buildAutoSyncFailureToast(analysisOutcome: AutoSyncAnalysisOutcome?): String? =
    when (analysisOutcome) {
        AutoSyncAnalysisOutcome.NO_FIT -> getString(R.string.autosync_toast_no_fit)
        AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE,
        AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS,
        AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE,
        AutoSyncAnalysisOutcome.INCONCLUSIVE,
        null,
        -> null
    }
