@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player.audiosync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.CuesWithTiming
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import com.nuvio.tv.ui.screens.player.parseSidecarTimedCuesRobust
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

/**
 * Keeps external subtitles in sync with the audio of the playing stream using Silero VAD v5.
 *
 * Compressed audio is copied as ExoPlayer demuxes it (see [AudioSyncExtractorsFactory]), decoded on
 * a background thread, turned into a speech timeline by Silero VAD, and aligned against the
 * subtitle cues. The resulting mapping is exposed as a [SubtitleSyncModel] (or extra delay through
 * [autoDelayMs]). One instance lives per active playback stream.
 */
internal class AudioSubtitleSyncController(
    context: Context,
    /** The user's current manual subtitle delay. */
    private val manualDelayMs: () -> Int,
    /** User-visible progress, called from background threads. */
    private val onStatus: (AudioSyncStatus) -> Unit = {},
    /** Asks for the subtitle [url] to be shown instead of the current one (it fits the audio). */
    private val requestSwitch: (url: String) -> Unit,
) : AudioSampleSink, PlaybackPcmListener {
    private val appContext = context.applicationContext ?: context
    private val timeline = SpeechTimeline()
    private val aligner: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "NuvioAudioSyncAlign").apply { isDaemon = true }
    }
    private val alignRunning = AtomicBoolean(false)
    private val sessionRequest = AtomicInteger(0)

    @Volatile
    private var decoder: AudioSyncDecoder? = null

    @Volatile
    private var decoderUnavailable = false

    private class Session(
        val key: String,
        val track: SubtitleSpeechTrack,
    ) {
        val tracker = AudioSyncTracker(track)
    }

    /** An addon or stream subtitle candidate: an alternative to the chosen one. */
    data class ReferenceCandidate(
        val url: String,
        val language: String,
        val headers: Map<String, String>,
        /** Name shown to the user. */
        val label: String = "",
    )

    private val fetchPool: ExecutorService = Executors.newFixedThreadPool(3) { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "NuvioAudioSyncFetch").apply { isDaemon = true }
    }

    private val urgentFetchPool: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "NuvioAudioSyncReference").apply { isDaemon = true }
    }

    @Volatile
    private var candidates: List<ReferenceCandidate> = emptyList()

    /** Parsed dialogue of reference subtitles by url; empty list = failed. */
    private val parsedReferences = ConcurrentHashMap<String, List<Triple<Long, Long, String>>>()
    private val referenceFetcher = ReferenceFetcher(
        normal = fetchPool,
        urgent = urgentFetchPool,
        parsed = parsedReferences,
        download = { url ->
            SharedReferenceCache.get(url)?.also { SyncLog.i("reference $url ready from an earlier download") }
                ?: downloadReference(url).also { SharedReferenceCache.put(url, it) }
        },
        log = SyncLog::w,
    )

    @Volatile
    private var estimated = false

    @Volatile
    private var liveOnly = false

    @Volatile
    private var sourceKey: String = ""
    private val preferences by lazy { appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE) }

    @Volatile
    private var session: Session? = null

    /** Other subtitles in the chosen one's language, tested against the audio while it is unsynced. */
    @Volatile
    private var pool: SubtitleCandidatePool? = null
    private var poolSession: Session? = null
    private val poolRequested = ConcurrentHashMap.newKeySet<String>()

    /** Subtitles switched away from on this stream; picking one again is respected. */
    private val switchedAway = ConcurrentHashMap.newKeySet<String>()

    /** Mapping of the subtitle being switched to, adopted as soon as its session starts. */
    private class Handover(val key: String, val model: SubtitleSyncModel)

    @Volatile
    private var handover: Handover? = null

    @Volatile
    private var mediaDurationMs = 0L

    private class SpotSource(
        val sourceKey: String,
        val uri: Uri,
        val dataSourceFactory: DataSource.Factory,
        val extractorsFactory: ExtractorsFactory,
    )

    @Volatile
    private var spotSource: SpotSource? = null
    private val spotSamplingStarted = AtomicBoolean(false)

    @Volatile
    private var spotBytesUsed = 0L

    private val spotRestarts = AtomicInteger(0)

    @Volatile
    private var model: SubtitleSyncModel? = null

    @Volatile
    private var manualDelayAtLockMs = 0

    @Volatile
    private var lockedAtElapsedMs = 0L

    /** How much of the film may be read ahead of playback; the user's setting. */
    @Volatile
    var samplingMode: AudioSamplingMode = AudioSamplingMode.LOW
        set(value) {
            field = value
            if (value != AudioSamplingMode.OFF && spotDeclined) {
                spotDeclined = false
                spotSamplingStarted.set(false)
            }
        }

    @Volatile
    private var spotDeclined = false

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) model = null
        }

    @Volatile
    private var playbackPositionMs = 0L

    @Volatile
    private var selectedAudioFormat: Format? = null

    @Volatile
    private var provisionalAudioFormat: Format? = null

    @Volatile
    private var released = false

    private var lastAlignedSession: Session? = null
    private var lastAlignVersion = -1L
    private var lastAlignAtMs = 0L

    /** Wraps [factory] so audio is tapped while it is demuxed. */
    fun wrap(factory: ExtractorsFactory): ExtractorsFactory = AudioSyncExtractorsFactory(factory, this)

    /**
     * Whether audio is analysed before any subtitle session exists, so a session that starts later
     * finds audio already heard.
     */
    @Volatile
    var listensBeforeSession: Boolean = true

    /** The stream this controller listens to (see [onSourceChanged]). */
    val currentSourceKey: String get() = sourceKey

    /** The mapping currently applied to the session's subtitle (subtitle time -> media time), if any. */
    fun currentModel(): SubtitleSyncModel? = model.takeIf { enabled && session != null }

    /** True when [currentModel] is confirmed rather than an early provisional estimate. */
    val isModelConfirmed: Boolean get() = enabled && session != null && model != null && !estimated

    data class LiveDiagnostics(
        val decoderName: String,
        val workerState: String,
        val encodedSamples: Long,
        val decodedMs: Long,
        val playbackMs: Long,
        val analysedSeconds: Double,
        val speechSeconds: Double,
        val liveOnly: Boolean,
        val decoderUnavailable: Boolean,
        val lastError: String?,
    )

    fun liveDiagnostics(): LiveDiagnostics {
        val stats = decoder?.liveStats()
        val speechDiag = timeline.diagnostics()
        return LiveDiagnostics(
            decoderName = stats?.decoderName ?: "none",
            workerState = stats?.workerState ?: if (decoderUnavailable) "unavailable" else "idle",
            encodedSamples = stats?.encodedSamples ?: 0L,
            decodedMs = stats?.decodedMs ?: 0L,
            playbackMs = stats?.playbackMs ?: 0L,
            analysedSeconds = speechDiag.analysedSeconds,
            speechSeconds = speechDiag.speechSeconds,
            liveOnly = liveOnly,
            decoderUnavailable = decoderUnavailable,
            lastError = stats?.lastError,
        )
    }

    /** Extra delay to add to the user's subtitle delay at the current playback position. */
    fun autoDelayMs(): Int {
        val current = model ?: return 0
        if (!enabled || session == null) return 0
        val totalMs = current.delayUsAt(playbackPositionMs * 1_000L) / 1_000.0
        return (totalMs - manualDelayAtLockMs).roundToInt()
    }

    /** Called on the main thread from the player's periodic ticker; [durationMs] <= 0 when unknown. */
    fun onPlaybackPosition(positionMs: Long, durationMs: Long = 0L) {
        playbackPositionMs = positionMs.coerceAtLeast(0L)
        if (durationMs > 0 && durationMs != mediaDurationMs) {
            mediaDurationMs = durationMs
            pool?.mediaDurationMs = durationMs
        }
        scheduleAlignment()
        maybeSampleSpots()
    }

    fun onSourceChanged(newSourceKey: String) {
        sourceKey = newSourceKey
        timeline.clear()
        decoder?.discontinuity()
        selectedAudioFormat = null
        provisionalAudioFormat = null
        stopPool()
        switchedAway.clear()
        handover = null
        spotSamplingStarted.set(false)
        spotBytesUsed = 0L
        spotRestarts.set(0)
        spotDeclined = false
        model = null
        lockedAtElapsedMs = 0L
        lastAlignVersion = -1L
        session?.let { current ->
            val restarted = Session(current.key, current.track)
            session = restarted
            startPool(restarted)
        }
    }

    /**
     * The stream the player is reading for [forSourceKey], so short stretches of audio from across
     * the film can be sampled ahead of playback (see [AudioSpotSampler]).
     */
    fun setSpotSource(
        forSourceKey: String,
        url: String,
        dataSourceFactory: DataSource.Factory,
        extractorsFactory: ExtractorsFactory,
        localEngine: Boolean,
    ) {
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val path = uri?.path.orEmpty().lowercase()
        val unavailable = when {
            localEngine -> "not used for torrent streams (would slow playback)"
            uri == null || (uri.scheme != "http" && uri.scheme != "https") -> "not available for this stream"
            path.endsWith(".m3u8") || path.endsWith(".mpd") -> "not available for playlist streams"
            else -> null
        }
        spotSource = if (unavailable == null) SpotSource(forSourceKey, uri!!, dataSourceFactory, extractorsFactory) else null
    }

    private fun maybeSampleSpots() {
        if (spotSamplingStarted.get()) return
        val source = spotSource ?: return
        val current = session ?: return
        if (!enabled || released || source.sourceKey != sourceKey || (model != null && !estimated)) return
        if (mediaDurationMs < MIN_SAMPLED_FILM_MS) return
        if (timeline.knownFrameCount() < SAMPLE_AFTER_FRAMES) return
        if (!spotSamplingStarted.compareAndSet(false, true)) return
        if (samplingMode == AudioSamplingMode.OFF) {
            SyncLog.i("audio sampling across the film is off")
            spotDeclined = true
            return
        }
        if (liveOnly) {
            SyncLog.i("audio sampling skipped: this audio can only be heard during playback")
            spotDeclined = true
            return
        }
        Thread({ sampleSpots(source, current) }, "NuvioAudioSyncSpots").apply {
            isDaemon = true
            start()
        }
    }

    private fun sampleSpots(source: SpotSource, current: Session) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val weights = runCatching { SileroVadBundle.load() }.getOrNull() ?: run {
            SyncLog.w("audio sampling skipped: speech detector weights unavailable")
            return
        }
        createDecoder()
        val decoders = ArrayList<AudioSyncDecoder>()
        val newWorker = {
            val analyzer = SpeechAnalyzer(SileroVad(weights), timeline)
            val spotDecoder = AudioSyncDecoder(analyzer, analyzer, allowVendorDecoders = false)
            synchronized(decoders) { decoders += spotDecoder }
            AudioSyncExtractorsFactory(source.extractorsFactory, SpotSink(spotDecoder))
        }
        val high = samplingMode == AudioSamplingMode.HIGH && isUnmetered(appContext)
        val spotCount = if (high) SPOT_COUNT else LOW_SPOT_COUNT
        val maxConnections = when {
            !high -> 1
            SpotConnections.isLowMemoryTv(appContext) -> LOW_MEMORY_SPOT_WORKERS
            else -> SPOT_WORKERS
        }
        val targetBytes = (if (high) TARGET_SPOT_BYTES else LOW_SPOT_BYTES) - spotBytesUsed
        val maxBytes = (if (high) MAX_SPOT_BYTES else LOW_SPOT_BYTES) - spotBytesUsed
        if (targetBytes < MIN_RESUMED_SPOT_BYTES) {
            SyncLog.i("audio sampling budget for this stream is spent")
            return
        }
        var planned = 0
        var sampled = 0
        try {
            val tracks = listOf(current.track) + candidates
                .mapNotNull { (parsedReferences[it.url] ?: SharedReferenceCache.get(it.url))?.takeIf { cues -> cues.isNotEmpty() } }
                .map(SubtitleSpeechTrack::fromCues)
            val coveredMs = timeline.segments(fromFrame = SpeechTimeline.frameForTimeUs(playbackPositionMs * 1_000L))
                .firstOrNull()?.let { (it.toFrame * SpeechTimeline.FRAME_DURATION_MS).toLong() } ?: 0L
            val notBeforeMs = if (playbackPositionMs < RESUME_THRESHOLD_MS) coveredMs + SPOT_MS else 0L
            val spots = DialogueSpotPlanner.plan(tracks, mediaDurationMs, spotCount, SPOT_MS, notBeforeMs)
                .filterNot { spotMs ->
                    val from = SpeechTimeline.frameForTimeUs(spotMs * 1_000L)
                    val to = SpeechTimeline.frameForTimeUs((spotMs + SPOT_MS) * 1_000L)
                    timeline.knownFramesIn(from, to) * 2 >= to - from
                }
            planned = spots.size
            if (spots.isEmpty()) {
                SyncLog.i("audio sampling skipped: no suitable dialogue spots")
                return
            }
            SyncLog.i("sampling audio at ${spots.map { it / 1_000 }}s")
            val sampler = AudioSpotSampler(source.uri, source.dataSourceFactory, targetBytes, maxBytes, MIN_SPOT_AUDIO_MS) {
                SyncLog.i("host refused another connection ($it); sampling continues on the open ones")
            }
            val result = sampler.run(
                spotsMs = spots,
                spotMs = SPOT_MS,
                maxWorkers = maxConnections,
                newWorker = newWorker,
                mayAddConnection = ::playbackBufferedAhead,
                isCancelled = {
                    released || !enabled || sourceKey != source.sourceKey || session == null ||
                        (model != null && !estimated)
                },
            ) { _, _ -> }
            sampled = result.sampled
            spotBytesUsed += result.bytes
            SyncLog.i(
                "sampled ${result.sampled} spots over ${result.connections} connection(s), " +
                    "${result.bytes / 1_000_000} MB, failure=${result.failure}",
            )
            synchronized(decoders) { decoders.toList() }.forEach { it.awaitDrained(DRAIN_TIMEOUT_MS) }
        } catch (error: Throwable) {
            SyncLog.w("audio sampling failed: ${error.message}")
        } finally {
            synchronized(decoders) { decoders.toList() }.forEachIndexed { index, sampledDecoder ->
                SyncLog.i("sampling decoder[$index] ${sampledDecoder.diagnostics()}")
                sampledDecoder.release()
            }
        }
        val cutShort = sampled < planned && session !== current && sourceKey == source.sourceKey &&
            !released && enabled && (model == null || estimated)
        if (cutShort && spotRestarts.incrementAndGet() <= MAX_SPOT_RESTARTS) {
            SyncLog.i("audio sampling cut short by a subtitle change ($sampled of $planned spots); resuming for the next subtitle")
            spotSamplingStarted.set(false)
        }
    }

    private fun playbackBufferedAhead(): Boolean {
        if (liveOnly) return true
        val playheadFrame = SpeechTimeline.frameForTimeUs(playbackPositionMs * 1_000L)
        val known = timeline.knownFramesIn(playheadFrame, playheadFrame + BUFFERED_AHEAD_FRAMES)
        return known >= BUFFERED_AHEAD_FRAMES * 8 / 10
    }

    private inner class SpotSink(private val decoder: AudioSyncDecoder) : AudioSampleSink {
        override fun wantsSamples(format: Format): Boolean {
            if (!enabled || released) return false
            val playing = selectedAudioFormat ?: provisionalAudioFormat ?: return false
            return matches(format, playing)
        }

        override fun onSample(format: Format, timeUs: Long, data: ByteArray, offset: Int, size: Int) {
            while (!decoder.offer(format, timeUs, data, offset, size)) {
                if (!decoder.accepts(format)) return
                Thread.sleep(SPOT_BACKOFF_MS)
            }
        }

        override fun onDiscontinuity() {
            decoder.discontinuity()
        }
    }

    fun onAudioTrackSelected(format: Format?) {
        if (format == null || selectedAudioFormat?.let { matches(it, format) } == true) return
        val previous = selectedAudioFormat
        selectedAudioFormat = format
        SyncLog.d("audio track selected: ${describe(format)}")
        if (previous != null) {
            timeline.clear()
            decoder?.discontinuity()
        }
    }

    /**
     * Starts syncing the subtitle identified by [key] with the given parsed cues. The dialogue track
     * is built on the background thread; the session becomes active afterwards unless another
     * subtitle was chosen meanwhile.
     */
    fun startSession(key: String, cues: List<CuesWithTiming>) {
        val request = sessionRequest.incrementAndGet()
        session = null
        stopPool()
        val handedOver = handover?.takeIf { it.key == key }
        handover = null
        model = null
        lockedAtElapsedMs = 0L
        estimated = false
        try {
            aligner.execute {
                val dialogue = dialogueOf(cues)
                val track = SubtitleSpeechTrack.fromCues(dialogue)
                if (sessionRequest.get() != request || released) return@execute
                if (track.size < MIN_TRACK_CUES) {
                    SyncLog.i("subtitle $key has only ${track.size} dialogue cues; audio sync skipped")
                    notify(AudioSyncStatus.Failed)
                    return@execute
                }
                if (createDecoder() == null) {
                    notify(AudioSyncStatus.Failed)
                    return@execute
                }
                if (sessionRequest.get() != request) return@execute
                val started = Session(key, track)
                session = started
                SyncLog.i("sync session started for $key with ${track.size} dialogue cues")
                if (!enabled) return@execute
                when {
                    handedOver != null -> adoptHandover(started, handedOver)
                    applyRemembered(started) -> Unit
                    else -> {
                        notify(AudioSyncStatus.Listening)
                        startPool(started)
                    }
                }
            }
        } catch (_: Exception) {
            // Executor already shut down: the player is being released.
        }
    }

    private fun dialogueOf(cues: List<CuesWithTiming>): List<Triple<Long, Long, String>> =
        cues.mapNotNull { entry ->
            val startUs = entry.startTimeUs
            if (startUs == C.TIME_UNSET) return@mapNotNull null
            val endUs = when {
                entry.endTimeUs != C.TIME_UNSET -> entry.endTimeUs
                entry.durationUs != C.TIME_UNSET -> startUs + entry.durationUs
                else -> return@mapNotNull null
            }
            val text = entry.cues.joinToString("\n") { it.text?.toString().orEmpty() }
            Triple(startUs / 1_000L, endUs / 1_000L, text)
        }

    fun stopSession() {
        sessionRequest.incrementAndGet()
        stopPool()
        lockedAtElapsedMs = 0L
        session?.let { current ->
            val evidence = timeline.diagnostics()
            SyncLog.i(
                "sync session stopped analysed=${evidence.analysedSeconds.toInt()}s" +
                    " speechActivity=${evidence.speechSeconds.toInt()}s waiting=${current.tracker.waitingReason}" +
                    " ${decoder?.diagnostics().orEmpty()}",
            )
        }
        session = null
        model = null
    }

    fun activeSessionKey(): String? = session?.key

    fun release() {
        released = true
        session = null
        stopPool()
        model = null
        decoder?.release()
        aligner.shutdownNow()
        fetchPool.shutdownNow()
        urgentFetchPool.shutdownNow()
    }

    /** Subtitles the user could pick; same-language alternatives join [SubtitleCandidatePool]. */
    fun setReferenceSubtitles(list: List<ReferenceCandidate>) {
        candidates = list
        session?.let { current -> if (model == null || estimated) startPool(current) }
    }

    private fun startPool(current: Session) {
        if (!enabled || released || session !== current || current.key in switchedAway) return
        val language = SubtitleCandidatePool.languageKey(candidates.firstOrNull { it.url == current.key }?.language)
            ?: return
        val alternatives = candidates
            .filter { it.url != current.key && SubtitleCandidatePool.languageKey(it.language) == language }
            .distinctBy { it.url }
            .take(MAX_ALTERNATIVES)
        if (alternatives.isEmpty()) return
        val active = synchronized(poolRequested) {
            if (poolSession !== current) {
                poolRequested.clear()
                poolSession = current
                pool = SubtitleCandidatePool(current.track) { SyncLog.i(it) }.apply {
                    mediaDurationMs = this@AudioSubtitleSyncController.mediaDurationMs
                }
                SyncLog.i("testing ${alternatives.size} other $language subtitles against the audio")
            }
            pool
        } ?: return
        for (alternative in alternatives) {
            if (!poolRequested.add(alternative.url)) continue
            fetchReference(alternative) { dialogue ->
                if (pool === active) active.addCandidate(alternative.url, dialogue)
            }
        }
    }

    private fun stopPool() {
        synchronized(poolRequested) {
            pool = null
            poolSession = null
            poolRequested.clear()
        }
    }

    private fun updatePool(current: Session) {
        val alternatives = pool ?: return
        if (session !== current || (model != null && !estimated)) return
        val winner = alternatives.update(timeline, SystemClock.elapsedRealtime()) ?: return
        if (session !== current || !enabled || released) return
        if (winner.chosen) {
            stopPool()
            if (model == null) manualDelayAtLockMs = manualDelayMs()
            current.tracker.adopt(winner.model)
            model = winner.model
            estimated = false
            lockedAtElapsedMs = SystemClock.elapsedRealtime()
            remember(current.key, winner.model)
            SyncLog.i("LOCK of the chosen subtitle via ${winner.method}: ${winner.model}")
            notify(
                AudioSyncStatus.Synced(
                    offsetMs = winner.model.delayUsAt(playbackPositionMs * 1_000L) / 1_000L,
                    rateCorrected = winner.model.segments.first().scale != 1.0,
                ),
            )
            return
        }
        SyncLog.i("SWITCHING subtitle ${current.key} -> ${winner.key} via ${winner.method}: ${winner.model}")
        switchedAway += current.key
        stopPool()
        remember(winner.key, winner.model)
        handover = Handover(winner.key, winner.model)
        requestSwitch(winner.key)
    }

    private fun adoptHandover(current: Session, handedOver: Handover) {
        manualDelayAtLockMs = manualDelayMs()
        current.tracker.adopt(handedOver.model)
        model = handedOver.model
        estimated = false
        lockedAtElapsedMs = SystemClock.elapsedRealtime()
        SyncLog.i("adopted mapping of switched-to subtitle ${handedOver.model}")
        notify(
            AudioSyncStatus.Synced(
                offsetMs = handedOver.model.delayUsAt(playbackPositionMs * 1_000L) / 1_000L,
                rateCorrected = handedOver.model.segments.first().scale != 1.0,
            ),
        )
    }

    private fun downloadWithRetry(candidate: ReferenceCandidate): String {
        var attempt = 0
        while (true) {
            try {
                return runBlocking {
                    AutomaticSubtitleSync.downloadSubtitleBody(
                        url = candidate.url,
                        headers = candidate.headers,
                        languageHint = candidate.language.takeIf { it.isNotBlank() },
                    )
                }
            } catch (error: Exception) {
                val throttled = error.message.orEmpty().contains("429")
                if (!throttled || ++attempt > DOWNLOAD_RETRIES || released) throw error
                Thread.sleep(DOWNLOAD_RETRY_DELAY_MS * attempt)
            }
        }
    }

    private fun fetchReference(
        candidate: ReferenceCandidate,
        urgent: Boolean = false,
        onReady: ((List<Triple<Long, Long, String>>) -> Unit)?,
    ) {
        referenceHeaders.putIfAbsent(candidate.url, candidate)
        referenceRequestedAt.putIfAbsent(candidate.url, SystemClock.elapsedRealtime())
        referenceFetcher.fetch(candidate.url, urgent, onReady)
    }

    private val referenceHeaders = ConcurrentHashMap<String, ReferenceCandidate>()
    private val referenceRequestedAt = ConcurrentHashMap<String, Long>()

    private fun downloadReference(url: String): List<Triple<Long, Long, String>> {
        val candidate = referenceHeaders[url] ?: ReferenceCandidate(url = url, language = "", headers = emptyMap())
        val startedAt = SystemClock.elapsedRealtime()
        val queuedMs = referenceRequestedAt[url]?.let { startedAt - it } ?: -1L
        return runCatching {
            val body = downloadWithRetry(candidate)
            val downloadedAt = SystemClock.elapsedRealtime()
            dialogueOf(parseSidecarTimedCuesRobust(body, url).cues).also { dialogue ->
                SyncLog.i(
                    "reference $url: queued ${queuedMs}ms, downloaded in ${downloadedAt - startedAt}ms, " +
                        "parsed in ${SystemClock.elapsedRealtime() - downloadedAt}ms (${dialogue.size} lines)",
                )
            }
        }.getOrElse {
            SyncLog.w("reference download failed for $url after ${SystemClock.elapsedRealtime() - startedAt}ms: ${it.message}")
            emptyList()
        }
    }

    private fun rememberKey(subtitleKey: String): String = "$REMEMBER_PREFIX${sourceKey.hashCode()}:${subtitleKey.hashCode()}"

    private fun remember(subtitleKey: String, synced: SubtitleSyncModel) {
        val segments = synced.segments.joinToString("|") { "${it.fromMediaMs},${it.scale},${it.shiftMs}" }
        runCatching { store(rememberKey(subtitleKey), segments) }
    }

    private fun store(key: String, segments: String) {
        val editor = preferences.edit().putString(key, "${System.currentTimeMillis()};$segments")
        val others = preferences.all.filterKeys { it != key }
        others.keys.filterNot { it.startsWith(REMEMBER_PREFIX) }.forEach(editor::remove)
        others.filterKeys { it.startsWith(REMEMBER_PREFIX) }
            .map { (stored, value) -> stored to ((value as? String)?.substringBefore(';')?.toLongOrNull() ?: 0L) }
            .sortedByDescending { it.second }
            .drop(MAX_REMEMBERED - 1)
            .forEach { (stored, _) -> editor.remove(stored) }
        editor.apply()
    }

    private fun parseRemembered(stored: String): SubtitleSyncModel? {
        val segments = stored.substringAfter(';').split('|').map { entry ->
            val parts = entry.split(',')
            SubtitleSyncSegment(
                fromMediaMs = parts.getOrNull(0)?.toLongOrNull() ?: return null,
                scale = parts.getOrNull(1)?.toDoubleOrNull() ?: return null,
                shiftMs = parts.getOrNull(2)?.toDoubleOrNull() ?: return null,
            )
        }
        return segments.takeIf { it.isNotEmpty() }?.let(::SubtitleSyncModel)
    }

    private fun applyRemembered(current: Session): Boolean {
        val stored = runCatching { preferences.getString(rememberKey(current.key), null) }.getOrNull() ?: return false
        val restored = parseRemembered(stored) ?: return false
        runCatching { store(rememberKey(current.key), stored.substringAfter(';')) }
        val scale = restored.segments.first().scale
        manualDelayAtLockMs = manualDelayMs()
        current.tracker.adopt(restored)
        model = restored
        estimated = false
        SyncLog.i("restored remembered sync $restored")
        notify(
            AudioSyncStatus.Synced(
                offsetMs = restored.delayUsAt(playbackPositionMs * 1_000L) / 1_000L,
                rateCorrected = scale != 1.0,
            ),
        )
        return true
    }

    private fun listening(): Boolean =
        session != null || (listensBeforeSession && timeline.knownFrameCount() < PRE_SESSION_FRAMES)

    override fun wantsSamples(format: Format): Boolean {
        if (!enabled || released || decoderUnavailable || !listening()) return false
        val selected = selectedAudioFormat
        if (selected != null) return matches(format, selected)
        val provisional = provisionalAudioFormat ?: format.also { provisionalAudioFormat = it }
        return matches(format, provisional)
    }

    override fun onSample(format: Format, timeUs: Long, data: ByteArray, offset: Int, size: Int) {
        if (!inDutyWindow(timeUs)) return
        val decoder = decoder ?: createDecoder() ?: return
        decoder.offer(format, timeUs, data, offset, size)
    }

    override fun onDiscontinuity() {
        decoder?.discontinuity()
    }

    override fun wantsPlaybackPcm(mediaTimeUs: Long, durationUs: Long): Boolean {
        if (!enabled || released || decoder == null || !listening()) return false
        if (mediaTimeUs < 0 || !inDutyWindow(mediaTimeUs)) return false
        return timeline.needsAnalysis(mediaTimeUs, durationUs)
    }

    override fun onPlaybackPcm(mono: FloatArray, frames: Int, sampleRate: Int, mediaTimeUs: Long) {
        decoder?.offerPlaybackPcm(mono, frames, sampleRate, mediaTimeUs)
    }

    private fun inDutyWindow(timeUs: Long): Boolean {
        if (session?.tracker?.model == null || lockedAtElapsedMs == 0L) return true
        if (SystemClock.elapsedRealtime() - lockedAtElapsedMs < FULL_ANALYSIS_AFTER_LOCK_MS) return true
        return (timeUs / DUTY_WINDOW_US) % DUTY_CYCLE == 0L
    }

    /** Warms the VAD decoder off the UI/audio thread so pre-session PCM listening works immediately. */
    fun prepareDecoderAsync() {
        if (!enabled || released || decoderUnavailable || decoder != null) return
        startAudioSyncThread("AudioSyncPreWarm") { createDecoder() }
    }

    @Synchronized
    private fun createDecoder(): AudioSyncDecoder? {
        decoder?.let { return it }
        if (decoderUnavailable || released) return null
        val weights = runCatching { SileroVadBundle.load() }.onFailure {
            SyncLog.w("could not load VAD weights: ${it.message}")
        }.getOrNull()
        if (weights == null) {
            decoderUnavailable = true
            notify(AudioSyncStatus.Failed)
            return null
        }
        val analyzer = SpeechAnalyzer(SileroVad(weights), timeline)
        val liveAnalyzer = SpeechAnalyzer(SileroVad(weights), timeline)
        return AudioSyncDecoder(analyzer, liveAnalyzer) { mime ->
            SyncLog.i("look-ahead capture unavailable for $mime; syncing from playback audio instead")
            liveOnly = true
            if (session != null) notify(AudioSyncStatus.LiveOnly(mime))
        }.also { decoder = it }
    }

    private fun scheduleAlignment() {
        val current = session ?: return
        if (!enabled || released) return
        val now = SystemClock.elapsedRealtime()
        val version = timeline.version
        val interval = if (current.tracker.model == null) SEARCH_INTERVAL_MS else ALIGN_INTERVAL_MS
        if (current === lastAlignedSession && (version == lastAlignVersion || now - lastAlignAtMs < interval)) {
            return
        }
        if (!alignRunning.compareAndSet(false, true)) return
        lastAlignedSession = current
        lastAlignVersion = version
        lastAlignAtMs = now
        val position = playbackPositionMs
        try {
            aligner.execute {
                try {
                    align(current, position)
                } catch (error: Throwable) {
                    SyncLog.w("alignment failed: ${error.message}")
                } finally {
                    alignRunning.set(false)
                }
            }
        } catch (_: Exception) {
            alignRunning.set(false)
        }
    }

    private fun align(current: Session, positionMs: Long) {
        val startedAt = SystemClock.elapsedRealtime()
        val outcome = current.tracker.update(timeline, positionMs)
        if (session !== current) return
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        when (outcome) {
            is AudioSyncTracker.Outcome.Provisional -> {
                val first = model == null
                if (first) manualDelayAtLockMs = manualDelayMs()
                model = outcome.model
                estimated = true
                SyncLog.i("provisional ${outcome.model} ${describe(outcome.estimate)} in ${elapsed}ms")
                if (first) {
                    notify(
                        AudioSyncStatus.Estimated(
                            offsetMs = outcome.model.delayUsAt(positionMs * 1_000L) / 1_000L,
                        ),
                    )
                }
            }
            is AudioSyncTracker.Outcome.Retracted -> {
                model = null
                estimated = false
                SyncLog.i("early estimate withdrawn ${describe(outcome.estimate)}")
                notify(AudioSyncStatus.Withdrawn)
            }
            is AudioSyncTracker.Outcome.Locked -> {
                if (model == null) manualDelayAtLockMs = manualDelayMs()
                lockedAtElapsedMs = SystemClock.elapsedRealtime()
                model = outcome.model
                estimated = false
                remember(current.key, outcome.model)
                SyncLog.i("LOCKED ${outcome.model} ${describe(outcome.estimate)} in ${elapsed}ms")
                notify(
                    AudioSyncStatus.Synced(
                        offsetMs = outcome.model.delayUsAt(positionMs * 1_000L) / 1_000L,
                        rateCorrected = outcome.estimate.scale != 1.0,
                    ),
                )
            }
            is AudioSyncTracker.Outcome.Refined -> {
                model = outcome.model
                SyncLog.i("refined ${outcome.model} ${describe(outcome.estimate)}")
            }
            is AudioSyncTracker.Outcome.Jumped -> {
                model = outcome.model
                SyncLog.i("jump detected ${outcome.model} ${describe(outcome.estimate)}")
                notify(AudioSyncStatus.Adjusted(offsetMs = outcome.model.delayUsAt(positionMs * 1_000L) / 1_000L))
            }
            is AudioSyncTracker.Outcome.Searching -> SyncLog.d(
                "searching ${outcome.estimate?.let(::describe) ?: "-"} known=${timeline.knownFrameCount()} in ${elapsed}ms",
            )
            else -> Unit
        }
        updatePool(current)
    }

    private fun notify(status: AudioSyncStatus) {
        try {
            onStatus(status)
        } catch (_: Throwable) {
        }
    }

    private fun describe(estimate: SubtitleAudioAligner.Estimate): String =
        "scale=${"%.5f".format(Locale.ROOT, estimate.scale)} shift=${estimate.shiftMs.roundToInt()}ms " +
            "peak=${"%.3f".format(Locale.ROOT, estimate.peak)} prominence=${"%.3f".format(Locale.ROOT, estimate.prominence)} " +
            "cues=${estimate.cueCount} speech=${estimate.speechSeconds.roundToInt()}s"

    private fun describe(format: Format): String =
        "${format.sampleMimeType} ${format.channelCount}ch ${format.sampleRate}Hz lang=${format.language} id=${format.id}"

    private fun isUnmetered(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return runCatching { !manager.isActiveNetworkMetered }.getOrDefault(false)
    }

    companion object {
        private const val MIN_TRACK_CUES = 20
        private const val ALIGN_INTERVAL_MS = 8_000L
        private const val SEARCH_INTERVAL_MS = 3_000L
        private const val PREFERENCES = "nuvio_audio_sync"
        private const val REMEMBER_PREFIX = "v3:"
        private const val MAX_REMEMBERED = 200
        private const val MAX_ALTERNATIVES = 12
        private const val DOWNLOAD_RETRIES = 3
        private const val DOWNLOAD_RETRY_DELAY_MS = 1_500L

        private const val SPOT_COUNT = 4
        private const val SPOT_WORKERS = SPOT_COUNT
        private const val LOW_MEMORY_SPOT_WORKERS = 2
        private const val SPOT_MS = 30_000L
        private const val TARGET_SPOT_BYTES = 150L * 1_000_000L
        private const val MAX_SPOT_BYTES = 400L * 1_000_000L
        private const val LOW_SPOT_COUNT = 3
        private const val MIN_RESUMED_SPOT_BYTES = 10L * 1_000_000L
        private const val MAX_SPOT_RESTARTS = 2
        private const val LOW_SPOT_BYTES = 75L * 1_000_000L
        private const val MIN_SPOT_AUDIO_MS = 8_000L
        private const val MIN_SAMPLED_FILM_MS = 20 * 60_000L
        private const val RESUME_THRESHOLD_MS = 10 * 60_000L
        private const val SPOT_BACKOFF_MS = 5L
        private const val DRAIN_TIMEOUT_MS = 10_000L

        private val SAMPLE_AFTER_FRAMES = (5_000 / SpeechTimeline.FRAME_DURATION_MS).toInt()
        private val BUFFERED_AHEAD_FRAMES = (15_000 / SpeechTimeline.FRAME_DURATION_MS).toInt()
        private val PRE_SESSION_FRAMES = (10 * 60 * 1_000 / SpeechTimeline.FRAME_DURATION_MS).toInt()
        private const val FULL_ANALYSIS_AFTER_LOCK_MS = 10 * 60_000L
        private const val DUTY_WINDOW_US = 60_000_000L
        private const val DUTY_CYCLE = 3L

        private val periodPrefix = Regex("^(\\d+:)+")

        private fun matches(a: Format, b: Format): Boolean {
            if (a == b) return true
            if (a.sampleMimeType != b.sampleMimeType) return false
            val aId = a.id?.replace(periodPrefix, "")
            val bId = b.id?.replace(periodPrefix, "")
            if (!aId.isNullOrEmpty() && !bId.isNullOrEmpty()) return aId == bId
            return a.language == b.language && a.channelCount == b.channelCount && a.sampleRate == b.sampleRate
        }
    }
}

/** Format of the audio track the player currently has selected, if any. */
internal fun Tracks.selectedAudioFormat(): Format? {
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
        for (index in 0 until group.length) {
            if (group.isTrackSelected(index)) return group.getTrackFormat(index)
        }
    }
    return null
}
