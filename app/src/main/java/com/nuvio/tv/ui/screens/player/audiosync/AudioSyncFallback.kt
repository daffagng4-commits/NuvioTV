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
import com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking
import com.nuvio.tv.ui.screens.player.PlayerRuntimeController
import com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCandidate
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import com.nuvio.tv.ui.screens.player.commitPreparedSidecarSubtitle
import com.nuvio.tv.ui.screens.player.currentSidecarGenerationFor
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

    private class Target(
        val url: String,
        val cues: List<CuesWithTiming>,
        val generation: Long,
    )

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

    private var unmatchedPlayedMs = 0L
    private var unmatchedReported = false
    private var lockConfirmed = false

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

    /** AutoSync started analysing a subtitle: listen meanwhile, so a takeover starts with audio. */
    fun arm() {
        stop(restoreOriginalOnMpv = false)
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

    /** AutoSync applied its own result: nothing is left for the audio to do. */
    fun disarm() {
        stop(restoreOriginalOnMpv = false)
    }

    /**
     * AutoSync kept [url]'s original timing, shown by the sidecar: sync it to the audio instead.
     * Waits briefly for the sidecar's cues, as AutoSync does before applying its own result.
     * Returns false when the fallback is off, so AutoSync reports the failure itself.
     */
    fun takeOver(url: String): Boolean {
        if (!AudioSyncSettings.fallbackEnabled.value || !controller.enabled) {
            disarm()
            return false
        }
        takeOverJob?.cancel()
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
                SubtitleSyncStatus.publish(AudioSyncStatus.Failed)
                return@launch disarm()
            }
            target.set(Target(url, cues, generation))
            appliedModel = null
            unmatchedPlayedMs = 0L
            unmatchedReported = false
            lockConfirmed = false
            startTicker()
            SyncLog.i("AutoSync kept the original timing of $url; syncing it to the audio")
            controller.startSession(url, cues)
        }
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

    private fun stillShown(current: Target): Boolean =
        sidecar.currentSidecarGenerationFor(current.url) == current.generation

    /** The user moved to another subtitle or track, or AutoSync starts over. */
    fun stop(restoreOriginalOnMpv: Boolean = false) {
        takeOverJob?.cancel()
        takeOverJob = null
        ticker?.cancel()
        ticker = null
        target.getAndSet(null)?.let { previous ->
            AutoSyncSyncedSubtitle.clear()
            sidecar.commitPreparedSidecarSubtitle(
                expectedCurrentUrl = previous.url,
                newUrl = previous.url,
                cues = previous.cues,
                expectedGeneration = previous.generation,
            )
        }
        appliedModel = null
        pendingStatus = null
        lockConfirmed = false
        SubtitleSyncStatus.clear()
        controller.listensBeforeSession = false
        controller.stopSession()
    }

    fun release() {
        stop(restoreOriginalOnMpv = false)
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
                    stop(restoreOriginalOnMpv = false)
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
                        is AudioSyncStatus.Synced, is AudioSyncStatus.Adjusted -> {
                            if (appliedModel != null && appliedModel === controller.currentModel()) {
                                lockConfirmed = true
                                AutoSyncSyncedSubtitle.mark(current.url)
                            } else if (controller.currentModel() != null) {
                                pendingStatus = status
                            }
                        }
                        AudioSyncStatus.Withdrawn -> {
                            if (controller.currentModel() == null && lockConfirmed) {
                                lockConfirmed = false
                                AutoSyncSyncedSubtitle.clear()
                                unmatchedPlayedMs = 0L
                                unmatchedReported = false
                            }
                        }
                        else -> Unit
                    }
                }
                if (current != null && target.get() === current && !unmatchedReported && !controller.isModelConfirmed) {
                    if (isPlaying) unmatchedPlayedMs += TICK_MS
                    if (unmatchedPlayedMs >= UNMATCHED_REPORT_MS) {
                        unmatchedReported = true
                        SyncLog.i("no audio match after ${unmatchedPlayedMs / 1_000}s of playback; still searching")
                        SubtitleSyncStatus.publish(AudioSyncStatus.Failed)
                    }
                }
                delay(TICK_MS)
            }
        }
    }

    private suspend fun apply(current: Target, model: SubtitleSyncModel?) {
        val retimed = withContext(Dispatchers.Default) { retime(current.cues, model) }
        if (target.get() !== current) return
        val committed = sidecar.commitPreparedSidecarSubtitle(
            expectedCurrentUrl = current.url,
            newUrl = current.url,
            cues = retimed,
            expectedGeneration = current.generation,
        )
        if (!committed) stop(restoreOriginalOnMpv = false)
    }

    /** Automatic switch to another subtitle that fits the audio via [SubtitleCandidatePool]. */
    private fun replaceSubtitle(url: String) {
        scope.launch {
            val current = target.get() ?: return@launch
            val candidate = candidates.firstOrNull { it.url == url } ?: return@launch
            val headers = getSubtitleHeaders(url)
            val cues = downloadCues(url, headers, candidate.language)
            if (cues.isEmpty() || target.get() !== current) return@launch
            val committed = sidecar.commitPreparedSidecarSubtitle(
                expectedCurrentUrl = current.url,
                newUrl = url,
                cues = cues,
                expectedGeneration = current.generation,
            )
            val generation = sidecar.currentSidecarGenerationFor(url)
            if (!committed || generation == null) return@launch
            val listener = appliedListenerOverride ?: getAppliedListener()
            target.set(Target(url, cues, generation))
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
        private const val CUES_WAIT_MS = 5_000L
        private const val CUES_POLL_MS = 50L
        private const val UNMATCHED_REPORT_MS = 5 * 60_000L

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
