@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.audiosync

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.libass.media.AssHandler
import com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking
import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncLibassSubtitles
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCandidate
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleTextRetimer
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import com.nuvio.tv.ui.screens.player.commitPreparedSidecarSubtitle
import com.nuvio.tv.ui.screens.player.currentSidecarGenerationFor
import com.nuvio.tv.ui.screens.player.isUsingMpvEngine
import com.nuvio.tv.ui.screens.player.parseSidecarTimedCuesRobust
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Audio subtitle sync (Silero VAD v5) as AutoSync's fallback for one ExoPlayer stream in NuvioTV.
 *
 * AutoSync decides first. While it analyses a subtitle the audio is already being listened to
 * ([arm]); when it keeps the subtitle's original timing the audio takes over ([takeOver]);
 * otherwise nothing more is done ([disarm]). The mapping found is applied by retiming the cues
 * the player's sidecar shows, leaving subtitle rendering untouched. When the sidecar moves on
 * (another subtitle or track), the fallback stops on its own.
 */
internal class AudioSyncFallback private constructor(
    context: Context,
    private val scope: CoroutineScope,
    private val player: ExoPlayer,
    private val sidecar: PlayerRuntimeController,
    private val playbackAudioTap: PlaybackAudioTap?,
    private val sourceUrl: String,
    sourceHeaders: Map<String, String>,
    private val getSubtitleHeaders: (String) -> Map<String, String>,
    private val onMimeTypeSelected: (String) -> Unit,
    private val onSubtitleDelayChanged: (Int) -> Unit,
    private val getAppliedListener: () -> ((subtitleUrl: String, delayMs: Int) -> Unit)?,
) {
    private val appContext = context.applicationContext ?: context
    private val controller = AudioSubtitleSyncController(
        context = appContext,
        // Subtitles are retimed in place, so the user's delay simply adds on top.
        manualDelayMs = { 0 },
        onStatus = ::onStatus,
        requestSwitch = ::replaceSubtitle,
    )

    private sealed interface Target {
        val url: String
        val cues: List<CuesWithTiming>

        class Sidecar(
            override val url: String,
            override val cues: List<CuesWithTiming>,
            val generation: Long,
        ) : Target

        class Libass(
            override val url: String,
            override val cues: List<CuesWithTiming>,
            val rawAssBody: String,
            val trackId: String,
            val assHandler: AssHandler,
        ) : Target
    }

    private val target = AtomicReference<Target?>(null)
    private var armed = false
    private var appliedModel: SubtitleSyncModel? = null
    private var ticker: Job? = null
    private var takeOverJob: Job? = null
    private var settingsJob: Job? = null
    private var pendingStatus: AudioSyncStatus? = null

    @Volatile
    private var candidates: List<AutoSyncSubtitleCandidate> = emptyList()

    @Volatile
    private var appliedListenerOverride: ((subtitleUrl: String, delayMs: Int) -> Unit)? = null

    @Volatile
    private var onAudioSyncedToast: ((subtitleUrl: String, offsetMs: Long) -> Unit)? = null

    @Volatile
    private var onAudioNoSignalToast: ((subtitleUrl: String) -> Unit)? = null

    private var unmatchedPlayedMs = 0L
    private var unmatchedReported = false
    private var noSignalReported = false
    private var lockConfirmed = false
    private var activeEngineLabel = ENGINE_EXO_SIDECAR
    private var activeRefOutcome: AutoSyncAnalysisOutcome? = null
    private var activePhase: SubtitleSyncPhase = SubtitleSyncPhase.AudioListening
    private var diagTickCounter = 0
    private var lastPublishedDetailLine: String? = null

    private val trackListener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            controller.onAudioTrackSelected(tracks.selectedAudioFormat())
        }
    }

    init {
        initialize(appContext)
        controller.listensBeforeSession = false
        controller.enabled = AudioSyncSettings.fallbackEnabled.value
        controller.samplingMode = AudioSyncSettings.samplingMode.value
        controller.onSourceChanged(sourceUrl)
        controller.setSpotSource(
            forSourceKey = sourceUrl,
            url = sourceUrl,
            dataSourceFactory = PlayerPlaybackNetworking.createDataSourceFactory(appContext, sourceHeaders),
            extractorsFactory = DefaultExtractorsFactory(),
            localEngine = isLoopback(sourceUrl),
        )
        player.addListener(trackListener)
        controller.onAudioTrackSelected(player.currentTracks.selectedAudioFormat())
        AudioSyncTaps.attach(controller, owner = sidecar, tap = playbackAudioTap)
        settingsJob = scope.launch {
            combine(
                AudioSyncSettings.fallbackEnabled,
                AutoSyncPreferences.enabled,
            ) { audio, auto -> audio && auto }
                .collect { enabled ->
                    if (!enabled) {
                        stop(restoreOriginalOnMpv = false)
                        controller.enabled = false
                    }
                }
        }
    }

    fun setCandidates(candidates: List<AutoSyncSubtitleCandidate>) {
        this.candidates = candidates
        if (armed) {
            controller.setReferenceSubtitles(referenceCandidates(candidates))
        }
    }

    fun setAppliedListener(listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?) {
        appliedListenerOverride = listener
    }

    fun setToastCallbacks(
        onSynced: ((subtitleUrl: String, offsetMs: Long) -> Unit)?,
        onNoSignal: ((subtitleUrl: String) -> Unit)?,
    ) {
        onAudioSyncedToast = onSynced
        onAudioNoSignalToast = onNoSignal
    }

    /** AutoSync started analysing a subtitle: listen meanwhile, so a takeover starts with audio. */
    fun arm() {
        stop(restoreOriginalOnMpv = false, clearUiSnapshot = false)
        if (!AudioSyncSettings.fallbackEnabled.value) return
        controller.enabled = true
        controller.samplingMode = AudioSyncSettings.samplingMode.value
        controller.listensBeforeSession = true
        controller.prepareDecoderAsync()
        armed = true
        controller.setReferenceSubtitles(referenceCandidates(candidates))
        startTicker()
    }

    private fun referenceCandidates(
        list: List<AutoSyncSubtitleCandidate>,
    ): List<AudioSubtitleSyncController.ReferenceCandidate> =
        list.distinctBy { it.url }.map { subtitle ->
            AudioSubtitleSyncController.ReferenceCandidate(
                url = subtitle.url,
                language = subtitle.language,
                headers = getSubtitleHeaders(subtitle.url),
                label = subtitle.name.orEmpty(),
            )
        }

    /** AutoSync finished its own path: stop audio work while keeping the current subtitle's UI status snapshot. */
    fun disarm() {
        stop(restoreOriginalOnMpv = false, clearUiSnapshot = false)
    }

    /**
     * AutoSync kept [url]'s original timing, shown by the sidecar: sync it to the audio instead.
     * Waits briefly for the sidecar's cues, as AutoSync does before applying its own result.
     * Returns false when the fallback is off, so AutoSync reports the failure itself.
     */
    fun takeOver(
        url: String,
        refOutcome: AutoSyncAnalysisOutcome? = null,
    ): Boolean {
        if (!AudioSyncSettings.fallbackEnabled.value || !controller.enabled) {
            disarm()
            return false
        }
        takeOverJob?.cancel()
        activeEngineLabel = ENGINE_EXO_SIDECAR
        activeRefOutcome = refOutcome
        activePhase = SubtitleSyncPhase.AudioListening
        publishSnapshot(url = url, force = true)
        SubtitleSyncStatus.publish(AudioSyncStatus.Listening)
        takeOverJob = scope.launch {
            var waitedMs = 0L
            while (
                sidecar.activeSidecarSubtitleKey == url &&
                sidecar.sidecarTimedCues.isEmpty() &&
                waitedMs < CUES_WAIT_MS
            ) {
                delay(CUES_POLL_MS)
                waitedMs += CUES_POLL_MS
            }
            val generation = sidecar.currentSidecarGenerationFor(url)
            val cues = sidecar.sidecarTimedCues
            if (generation == null || cues.isEmpty()) {
                activePhase = SubtitleSyncPhase.Failed("EMPTY_CUES")
                publishSnapshot(url = url, extraNote = "cue kosong", force = true)
                SubtitleSyncStatus.publish(AudioSyncStatus.Failed)
                return@launch disarm()
            }
            target.set(Target.Sidecar(url, cues, generation))
            appliedModel = null
            unmatchedPlayedMs = 0L
            unmatchedReported = false
            noSignalReported = false
            lockConfirmed = false
            diagTickCounter = 0
            startTicker()
            SyncLog.i("AutoSync kept the original timing of $url; syncing sidecar to the audio")
            controller.startSession(url, cues)
        }
        return true
    }

    /**
     * AutoSync kept an ASS/SSA subtitle's original timing drawn by libass: sync it to the audio
     * by rewriting only Dialogue Start/End times and swapping them via [AutoSyncLibassSubtitles].
     */
    fun takeOverLibass(
        url: String,
        trackId: String,
        assHandler: AssHandler,
        rawAssBody: String,
        cues: List<CuesWithTiming>,
        refOutcome: AutoSyncAnalysisOutcome? = null,
    ): Boolean {
        if (!AudioSyncSettings.fallbackEnabled.value || !controller.enabled) {
            disarm()
            return false
        }
        if (cues.isEmpty()) {
            activeEngineLabel = ENGINE_EXO_LIBASS
            activeRefOutcome = refOutcome
            activePhase = SubtitleSyncPhase.Failed("EMPTY_CUES")
            publishSnapshot(url = url, extraNote = "cue ASS kosong", force = true)
            SubtitleSyncStatus.publish(AudioSyncStatus.Failed)
            disarm()
            return false
        }
        takeOverJob?.cancel()
        activeEngineLabel = ENGINE_EXO_LIBASS
        activeRefOutcome = refOutcome
        activePhase = SubtitleSyncPhase.AudioListening
        target.set(Target.Libass(url, cues, rawAssBody, trackId, assHandler))
        appliedModel = null
        unmatchedPlayedMs = 0L
        unmatchedReported = false
        noSignalReported = false
        lockConfirmed = false
        diagTickCounter = 0
        publishSnapshot(url = url, force = true)
        SubtitleSyncStatus.publish(AudioSyncStatus.Listening)
        startTicker()
        SyncLog.i("AutoSync kept the original timing of ASS $url; syncing libass to the audio")
        controller.startSession(url, cues)
        return true
    }

    private suspend fun downloadCues(
        url: String,
        headers: Map<String, String>,
        languageHint: String? = null,
    ): List<CuesWithTiming> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = AutomaticSubtitleSync.downloadSubtitleBody(
                    url = url,
                    headers = headers,
                    languageHint = languageHint,
                )
                parseSidecarTimedCuesRobust(body, url).cues
            }.getOrDefault(emptyList())
        }

    private fun stillShown(current: Target): Boolean = when (current) {
        is Target.Sidecar -> sidecar.currentSidecarGenerationFor(current.url) == current.generation
        is Target.Libass -> !sidecar.isUsingMpvEngine() &&
            sidecar._exoPlayer === player &&
            sidecar.currentStreamUrl == sourceUrl &&
            sidecar._uiState.value.selectedAddonSubtitle?.url == current.url
    }

    /** The user moved to another subtitle or track, or AutoSync starts over. */
    fun stop(
        restoreOriginalOnMpv: Boolean = false,
        clearUiSnapshot: Boolean = true,
    ) {
        takeOverJob?.cancel()
        takeOverJob = null
        ticker?.cancel()
        ticker = null
        target.getAndSet(null)?.let { previous ->
            AutoSyncSyncedSubtitle.clear()
            when (previous) {
                is Target.Sidecar -> {
                    sidecar.commitPreparedSidecarSubtitle(
                        expectedCurrentUrl = previous.url,
                        newUrl = previous.url,
                        cues = previous.cues,
                        expectedGeneration = previous.generation,
                    )
                }
                is Target.Libass -> {
                    if (stillShown(previous)) {
                        scope.launch {
                            AutoSyncLibassSubtitles.apply(
                                assHandler = previous.assHandler,
                                trackId = previous.trackId,
                                retimedText = previous.rawAssBody,
                            )
                        }
                    }
                }
            }
        }
        appliedModel = null
        pendingStatus = null
        lockConfirmed = false
        noSignalReported = false
        lastPublishedDetailLine = null
        SubtitleSyncStatus.clear(clearUi = clearUiSnapshot)
        controller.listensBeforeSession = false
        controller.stopSession()
    }

    fun release() {
        stop(restoreOriginalOnMpv = false, clearUiSnapshot = true)
        settingsJob?.cancel()
        player.removeListener(trackListener)
        AudioSyncTaps.detach(controller, owner = sidecar, tap = playbackAudioTap)
        controller.release()
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                val current = target.get()
                if (current != null && !stillShown(current)) {
                    stop(restoreOriginalOnMpv = false, clearUiSnapshot = false)
                    return@launch
                }
                val positionMs = player.currentPosition.coerceAtLeast(0L)
                val durationMs = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                val isPlaying = player.isPlaying
                controller.onPlaybackPosition(positionMs, durationMs)
                val model = controller.currentModel()
                if (current != null && model !== appliedModel) {
                    appliedModel = model
                    apply(current, model)
                }
                val status = pendingStatus
                pendingStatus = null
                if (current != null && target.get() === current && status != null) {
                    SubtitleSyncStatus.publish(status)
                    when (status) {
                        is AudioSyncStatus.Estimated -> {
                            activePhase = SubtitleSyncPhase.AudioEstimated(status.offsetMs)
                            publishSnapshot(url = current.url, force = true)
                        }
                        is AudioSyncStatus.Synced -> {
                            if (appliedModel != null && appliedModel === controller.currentModel()) {
                                lockConfirmed = true
                                AutoSyncSyncedSubtitle.mark(current.url)
                                activePhase = SubtitleSyncPhase.AudioSynced(status.offsetMs, status.rateCorrected)
                                publishSnapshot(url = current.url, force = true)
                                onAudioSyncedToast?.invoke(current.url, status.offsetMs)
                            } else if (controller.currentModel() != null) {
                                pendingStatus = status
                            }
                        }
                        is AudioSyncStatus.Adjusted -> {
                            if (appliedModel != null && appliedModel === controller.currentModel()) {
                                lockConfirmed = true
                                AutoSyncSyncedSubtitle.mark(current.url)
                                activePhase = SubtitleSyncPhase.AudioAdjusted(status.offsetMs)
                                publishSnapshot(url = current.url, force = true)
                            } else if (controller.currentModel() != null) {
                                pendingStatus = status
                            }
                        }
                        is AudioSyncStatus.LiveOnly -> {
                            activePhase = SubtitleSyncPhase.AudioLiveOnly(status.mimeType)
                            publishSnapshot(url = current.url, force = true)
                        }
                        AudioSyncStatus.Withdrawn -> {
                            if (controller.currentModel() == null && lockConfirmed) {
                                lockConfirmed = false
                                AutoSyncSyncedSubtitle.clear()
                                unmatchedPlayedMs = 0L
                                unmatchedReported = false
                            }
                            activePhase = SubtitleSyncPhase.AudioListening
                            publishSnapshot(url = current.url, extraNote = "estimasi dibatalkan", force = true)
                        }
                        AudioSyncStatus.Failed -> {
                            activePhase = SubtitleSyncPhase.Failed("AUDIO_FAILED")
                            publishSnapshot(url = current.url, force = true)
                        }
                        AudioSyncStatus.Listening -> {
                            activePhase = SubtitleSyncPhase.AudioListening
                            publishSnapshot(url = current.url, force = true)
                        }
                    }
                }
                if (current != null && target.get() === current) {
                    if (!controller.isModelConfirmed && isPlaying) {
                        unmatchedPlayedMs += TICK_MS
                    }
                    val diag = controller.liveDiagnostics()
                    if (activePhase is SubtitleSyncPhase.AudioNoSignal &&
                        (diag.decodedMs > 0L || diag.playbackMs > 0L || diag.analysedSeconds > 0.0)
                    ) {
                        activePhase = SubtitleSyncPhase.AudioListening
                        publishSnapshot(url = current.url, force = true)
                    }
                    if (shouldReportNoAudioSignal(
                            isPlayingElapsedMs = unmatchedPlayedMs,
                            decodedMs = diag.decodedMs,
                            playbackMs = diag.playbackMs,
                            analysedSeconds = diag.analysedSeconds,
                            alreadyReported = noSignalReported,
                            isModelConfirmed = controller.isModelConfirmed,
                            thresholdMs = NO_SIGNAL_REPORT_MS,
                        )
                    ) {
                        noSignalReported = true
                        val elapsedSec = (unmatchedPlayedMs / 1_000L).toInt()
                        activePhase = SubtitleSyncPhase.AudioNoSignal(elapsedSec)
                        SyncLog.i("no audio captured after ${elapsedSec}s of playback (decoded=0ms, playback=0ms)")
                        publishSnapshot(
                            url = current.url,
                            extraNote = "0ms audio — cek passthrough/codec",
                            force = true,
                        )
                        onAudioNoSignalToast?.invoke(current.url)
                    } else if (!unmatchedReported && !controller.isModelConfirmed &&
                        unmatchedPlayedMs >= UNMATCHED_REPORT_MS
                    ) {
                        unmatchedReported = true
                        activePhase = SubtitleSyncPhase.Failed("NO_AUDIO_MATCH")
                        SyncLog.i("no audio match after ${unmatchedPlayedMs / 1_000}s of playback; still searching")
                        publishSnapshot(
                            url = current.url,
                            extraNote = "belum cocok >${unmatchedPlayedMs / 60_000}m",
                            force = true,
                        )
                        SubtitleSyncStatus.publish(AudioSyncStatus.Failed)
                    } else if (++diagTickCounter >= DIAG_REFRESH_TICKS) {
                        diagTickCounter = 0
                        publishSnapshot(url = current.url, force = false)
                    }
                }
                delay(TICK_MS)
            }
        }
    }

    private fun publishSnapshot(
        url: String,
        extraNote: String? = null,
        force: Boolean,
    ) {
        val diag = controller.liveDiagnostics()
        val detail = SubtitleSyncDiagnosticsFormatter.buildAudioDetailLine(
            engineLabel = activeEngineLabel,
            refOutcome = activeRefOutcome,
            diag = diag,
            extraNote = extraNote,
        )
        if (!force && detail == lastPublishedDetailLine) return
        lastPublishedDetailLine = detail
        SubtitleSyncStatus.publishUiSnapshot(
            SubtitleSyncUiSnapshot(
                subtitleUrl = url,
                engineLabel = activeEngineLabel,
                phase = activePhase,
                detailLine = detail,
            ),
        )
    }

    private suspend fun apply(current: Target, model: SubtitleSyncModel?) {
        when (current) {
            is Target.Sidecar -> {
                val retimed = withContext(Dispatchers.Default) { retime(current.cues, model) }
                if (target.get() !== current) return
                val committed = sidecar.commitPreparedSidecarSubtitle(
                    expectedCurrentUrl = current.url,
                    newUrl = current.url,
                    cues = retimed,
                    expectedGeneration = current.generation,
                )
                if (!committed) stop(restoreOriginalOnMpv = false, clearUiSnapshot = false)
            }
            is Target.Libass -> {
                val textToApply = if (model == null) {
                    current.rawAssBody
                } else {
                    withContext(Dispatchers.Default) {
                        AutoSyncSubtitleTextRetimer.retimeAss(current.rawAssBody, model)
                    } ?: current.rawAssBody
                }
                if (target.get() !== current || !stillShown(current)) return
                AutoSyncLibassSubtitles.apply(
                    assHandler = current.assHandler,
                    trackId = current.trackId,
                    retimedText = textToApply,
                )
            }
        }
    }

    /** Automatic switch to another subtitle that fits the audio via [SubtitleCandidatePool]. */
    private fun replaceSubtitle(url: String) {
        scope.launch {
            val current = target.get() ?: return@launch
            if (current is Target.Libass) {
                // Keep libass target stable; never mix sidecar replacement into an active ASS track.
                return@launch
            }
            val sidecarTarget = current as Target.Sidecar
            val candidate = candidates.firstOrNull { it.url == url } ?: return@launch
            val headers = getSubtitleHeaders(url)
            val cues = downloadCues(url, headers, candidate.language)
            if (cues.isEmpty() || target.get() !== sidecarTarget) return@launch
            val committed = sidecar.commitPreparedSidecarSubtitle(
                expectedCurrentUrl = sidecarTarget.url,
                newUrl = url,
                cues = cues,
                expectedGeneration = sidecarTarget.generation,
            )
            val generation = sidecar.currentSidecarGenerationFor(url)
            if (!committed || generation == null) return@launch
            val listener = appliedListenerOverride ?: getAppliedListener()
            target.set(Target.Sidecar(url, cues, generation))
            appliedModel = null
            onMimeTypeSelected(PlayerSubtitleUtils.mimeTypeFromUrl(url))
            onSubtitleDelayChanged(0)
            listener?.invoke(url, 0)
            // The new session adopts the mapping the switch was decided with.
            controller.startSession(url, cues)
        }
    }

    private fun onStatus(status: AudioSyncStatus) {
        if (status !is AudioSyncStatus.Synced && status !is AudioSyncStatus.Adjusted &&
            status !is AudioSyncStatus.Estimated &&
            status != AudioSyncStatus.Withdrawn && status != AudioSyncStatus.Failed &&
            status !is AudioSyncStatus.LiveOnly
        ) {
            return
        }
        val current = target.get() ?: return
        scope.launch {
            if (target.get() === current) pendingStatus = status
        }
    }

    companion object {
        private const val TICK_MS = 250L
        private const val DIAG_REFRESH_TICKS = 4
        private const val CUES_WAIT_MS = 5_000L
        private const val CUES_POLL_MS = 50L
        private const val NO_SIGNAL_REPORT_MS = AUDIO_NO_SIGNAL_THRESHOLD_MS
        private const val UNMATCHED_REPORT_MS = 5 * 60_000L
        private const val ENGINE_EXO_SIDECAR = "ExoPlayer"
        private const val ENGINE_EXO_LIBASS = "ExoPlayer+libass"

        /** Settings persistence and Silero VAD bundle initialization. Safe to call repeatedly. */
        fun initialize(context: Context) {
            AudioSyncPlatform.ensureInitialized(context)
        }

        fun forExoPlayer(
            context: Context,
            scope: CoroutineScope,
            player: ExoPlayer,
            sidecar: PlayerRuntimeController,
            sourceUrl: String,
            sourceHeaders: Map<String, String>,
            getSubtitleHeaders: (String) -> Map<String, String>,
            onMimeTypeSelected: (String) -> Unit,
            onSubtitleDelayChanged: (Int) -> Unit,
            getAppliedListener: () -> ((subtitleUrl: String, delayMs: Int) -> Unit)?,
            playbackAudioTap: PlaybackAudioTap? = AudioSyncTaps.tapFor(sidecar),
        ): AudioSyncFallback? {
            initialize(context)
            if (!AudioSyncSettings.fallbackEnabled.value) return null
            return AudioSyncFallback(
                context = context,
                scope = scope,
                player = player,
                sidecar = sidecar,
                playbackAudioTap = playbackAudioTap,
                sourceUrl = sourceUrl,
                sourceHeaders = sourceHeaders,
                getSubtitleHeaders = getSubtitleHeaders,
                onMimeTypeSelected = onMimeTypeSelected,
                onSubtitleDelayChanged = onSubtitleDelayChanged,
                getAppliedListener = getAppliedListener,
            )
        }

        private fun isLoopback(url: String): Boolean = runCatching {
            val host = Uri.parse(url).host.orEmpty().lowercase()
            host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
        }.getOrDefault(false)

        /**
         * [cues] placed on the media timeline by [model] (subtitle time -> media time); the
         * original cues when there is no mapping. Lines of a scene the release cuts are dropped.
         */
        internal fun retime(cues: List<CuesWithTiming>, model: SubtitleSyncModel?): List<CuesWithTiming> {
            if (model == null) return cues
            return cues.mapNotNull { entry ->
                if (entry.startTimeUs == C.TIME_UNSET) return@mapNotNull entry
                val startUs = model.mediaTimeUs(entry.startTimeUs) ?: return@mapNotNull null
                val durationUs = when {
                    entry.durationUs != C.TIME_UNSET -> entry.durationUs
                    entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs - entry.startTimeUs
                    else -> C.TIME_UNSET
                }
                val scaledUs = if (durationUs == C.TIME_UNSET) {
                    durationUs
                } else {
                    (durationUs * model.segmentAt(startUs / 1_000L).scale).toLong()
                }
                CuesWithTiming(entry.cues, startUs, scaledUs)
            }.sortedBy { it.startTimeUs }
        }
    }
}

/**
 * Routes audio the player demuxes or plays to the fallback of the stream being played. The
 * player's extractors and [PlaybackAudioTap] sink wrapper are created before [AudioSyncFallback],
 * so they look up the controller's tap here without modifying `PlayerRuntimeController.kt`.
 */
internal object AudioSyncTaps {
    private val lock = Any()
    private val tapsByController = WeakHashMap<PlayerRuntimeController, PlaybackAudioTap>()
    private val listenersByController =
        WeakHashMap<PlayerRuntimeController, Pair<AudioSubtitleSyncController, PlaybackPcmListener>>()

    @Volatile
    private var active: AudioSubtitleSyncController? = null

    fun wrapAudioSink(controller: PlayerRuntimeController, sink: AudioSink): AudioSink = synchronized(lock) {
        val tap = PlaybackAudioTap(sink)
        listenersByController[controller]?.let { (_, listener) -> tap.setListener(listener) }
        tapsByController[controller] = tap
        tap
    }

    fun tapFor(controller: PlayerRuntimeController): PlaybackAudioTap? = synchronized(lock) {
        tapsByController[controller]
    }

    fun attach(
        controller: AudioSubtitleSyncController,
        owner: PlayerRuntimeController? = null,
        tap: PlaybackAudioTap? = null,
    ) {
        active = controller
        val listener = object : PlaybackPcmListener {
            override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean =
                active === controller && controller.wantsPlaybackPcm(mediaTimeUs, durationUs)

            override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
                if (active === controller) {
                    controller.onPlaybackPcm(mono, frames, sampleRate, mediaTimeUs)
                }
            }
        }
        synchronized(lock) {
            if (owner != null) {
                listenersByController[owner] = controller to listener
                (tap ?: tapsByController[owner])?.setListener(listener)
            } else if (tap != null) {
                tap.setListener(listener)
            } else {
                tapsByController.values.forEach { it.setListener(listener) }
            }
        }
    }

    fun detach(
        controller: AudioSubtitleSyncController,
        owner: PlayerRuntimeController? = null,
        tap: PlaybackAudioTap? = null,
    ) {
        if (active === controller) active = null
        synchronized(lock) {
            if (owner != null) {
                val current = listenersByController[owner]
                if (current == null || current.first === controller) {
                    listenersByController.remove(owner)
                    (tap ?: tapsByController[owner])?.setListener(null)
                }
            } else if (tap != null) {
                tap.setListener(null)
            } else {
                tapsByController.values.forEach { it.setListener(null) }
            }
        }
    }

    /** Copies the audio of [sourceKey]'s stream while it is demuxed (look-ahead). */
    fun wrapExtractors(factory: ExtractorsFactory, sourceKey: String): ExtractorsFactory =
        AudioSyncExtractorsFactory(
            factory,
            object : AudioSampleSink {
                private fun current() = active?.takeIf { it.currentSourceKey == sourceKey }

                override fun wantsSamples(format: Format): Boolean = current()?.wantsSamples(format) == true

                override fun onSample(format: Format, timeUs: Long, data: ByteArray, offset: Int, size: Int) {
                    current()?.onSample(format, timeUs, data, offset, size)
                }

                override fun onDiscontinuity() {
                    current()?.onDiscontinuity()
                }
            },
        )
}
