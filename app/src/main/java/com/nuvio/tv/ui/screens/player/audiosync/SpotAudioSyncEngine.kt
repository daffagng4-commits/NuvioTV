package com.nuvio.tv.ui.screens.player.audiosync

import com.nuvio.tv.ui.screens.player.autosync.AutoSyncSubtitleCueParser
import com.nuvio.tv.ui.screens.player.autosync.AutomaticSubtitleSync
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class AudioSyncReference(
    val url: String,
    val language: String,
    val headers: Map<String, String>,
)

internal class AudioSyncSpotRequest(
    val url: String,
    val headers: Map<String, String>,
    val spotsMs: List<Long>,
    val spotMs: Long,
    val targetBytes: Long,
    val maxBytes: Long,
    val minSpotMs: Long,
    val audioLanguage: String?,
)

internal class AudioSyncSpotResult(val sampled: Int, val bytes: Long, val failure: String?)

internal interface AudioSyncSpotSink {
    fun isCancelled(): Boolean

    fun onPcm(samples: FloatArray, count: Int, sampleRate: Int, timeUs: Long)

    fun onSpotEnd()
}

internal interface AudioSyncSpotReader {
    fun isUnmetered(): Boolean

    fun read(request: AudioSyncSpotRequest, sink: AudioSyncSpotSink): AudioSyncSpotResult
}

internal class SpotAudioSyncEngine(
    private val reader: AudioSyncSpotReader,
    private val log: (String) -> Unit,
    private val onStatus: (AudioSyncStatus) -> Unit,
    private val requestSwitch: (url: String) -> Unit = {},
    private val downloadSubtitle: suspend (AudioSyncReference) -> String = { candidate ->
        AutomaticSubtitleSync.downloadSubtitleBody(url = candidate.url, headers = candidate.headers)
    },
    private val loadVadWeights: () -> SileroVadWeights? = { runCatching { SileroVadBundle.load() }.getOrNull() },
) {
    private class Session(
        val key: String,
        val track: SubtitleSpeechTrack,
    ) {
        val tracker = AudioSyncTracker(track)
    }

    private class Handover(val key: String, val model: SubtitleSyncModel, val method: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val serial = Dispatchers.Default.limitedParallelism(1)
    private val timeline = SpeechTimeline()
    private val sessionRequest = AtomicInteger(0)
    private val alignRunning = AtomicBoolean(false)
    private val spotSamplingStarted = AtomicBoolean(false)
    private val spotRestarts = AtomicInteger(0)
    private val referenceLock = Any()
    private val parsedReferences = HashMap<String, List<Triple<Long, Long, String>>>()
    private val pendingReferences = HashMap<String, MutableList<(List<Triple<Long, Long, String>>) -> Unit>>()
    private val poolLock = Any()
    private val poolCandidatesRequested = HashSet<String>()
    private val switchedAway = HashSet<String>()
    private val poolVersion = AtomicLong(0L)

    @Volatile
    private var pool: SubtitleCandidatePool? = null
    private var poolSession: Session? = null

    @Volatile
    private var handover: Handover? = null

    @Volatile
    private var session: Session? = null

    @Volatile
    private var model: SubtitleSyncModel? = null

    @Volatile
    private var estimated = false

    @Volatile
    private var released = false

    @Volatile
    private var sourceUrl: String? = null

    @Volatile
    private var sourceHeaders: Map<String, String> = emptyMap()

    @Volatile
    private var mediaDurationMs = 0L

    @Volatile
    private var playbackPositionMs = 0L

    @Volatile
    private var spotBytesUsed = 0L

    @Volatile
    private var spotDeclined = false

    @Volatile
    private var spotUnavailableReason: String? = null

    @Volatile
    private var candidates: List<AudioSyncReference> = emptyList()

    private var lastAlignedSession: Session? = null
    private var lastAlignVersion = -1L
    private var lastPoolVersion = -1L
    private var lastAlignAtMs = 0L

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) model = null
        }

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
    var audioLanguage: String? = null

    fun setSource(url: String, headers: Map<String, String>) {
        if (url == sourceUrl) return
        sourceUrl = url
        sourceHeaders = headers
        spotUnavailableReason = if (isPlaylistUrl(url)) "not available for playlist streams" else null
        timeline.clear()
        stopPool()
        synchronized(poolLock) { switchedAway.clear() }
        handover = null
        spotSamplingStarted.set(false)
        spotBytesUsed = 0L
        spotRestarts.set(0)
        spotDeclined = false
        model = null
        estimated = false
    }

    fun currentModel(): SubtitleSyncModel? = model.takeIf { enabled && session != null }

    /** True when [currentModel] is confirmed rather than an early provisional estimate. */
    val isModelConfirmed: Boolean get() = enabled && session != null && model != null && !estimated

    fun setReferenceSubtitles(list: List<AudioSyncReference>) {
        candidates = list
        session?.let { current -> if (model == null || estimated) startPool(current) }
    }

    fun startSession(key: String, dialogue: List<Triple<Long, Long, String>>) {
        val request = sessionRequest.incrementAndGet()
        session = null
        stopPool()
        val handedOver = handover?.takeIf { it.key == key }
        handover = null
        model = null
        estimated = false
        scope.launch(serial) {
            val track = SubtitleSpeechTrack.fromCues(dialogue)
            if (sessionRequest.get() != request || released) return@launch
            if (track.size < MIN_TRACK_CUES) {
                log("subtitle $key has only ${track.size} dialogue cues; audio sync skipped")
                notify(AudioSyncStatus.Failed)
                return@launch
            }
            val started = Session(key, track)
            session = started
            log("sync session started for $key with ${track.size} dialogue cues")
            if (!enabled) return@launch
            if (handedOver != null) {
                adoptHandover(started, handedOver)
                return@launch
            }
            notify(AudioSyncStatus.Listening)
            startPool(started)
        }
    }

    fun stopSession() {
        sessionRequest.incrementAndGet()
        stopPool()
        session = null
        model = null
        estimated = false
    }

    fun onPlaybackPosition(positionMs: Long, durationMs: Long) {
        playbackPositionMs = positionMs.coerceAtLeast(0L)
        if (durationMs > 0) {
            mediaDurationMs = durationMs
            pool?.mediaDurationMs = durationMs
        }
        scheduleAlignment()
        maybeSampleSpots()
    }

    fun release() {
        released = true
        session = null
        stopPool()
        model = null
        estimated = false
        scope.cancel()
    }

    private fun fetchReference(
        candidate: AudioSyncReference,
        onReady: ((List<Triple<Long, Long, String>>) -> Unit)?,
    ) {
        val ready = synchronized(referenceLock) {
            parsedReferences[candidate.url]?.let { return@synchronized it }
            val waiting = pendingReferences[candidate.url]
            if (waiting != null) {
                if (onReady != null) waiting += onReady
                return@synchronized null
            }
            pendingReferences[candidate.url] = ArrayList<(List<Triple<Long, Long, String>>) -> Unit>().also { list ->
                if (onReady != null) list += onReady
            }
            scope.launch(Dispatchers.IO) {
                val dialogue = downloadDialogue(candidate)
                val listeners = synchronized(referenceLock) {
                    parsedReferences[candidate.url] = dialogue
                    pendingReferences.remove(candidate.url).orEmpty()
                }
                listeners.forEach { runCatching { it(dialogue) } }
            }
            null
        }
        if (ready != null) onReady?.invoke(ready)
    }

    private suspend fun downloadDialogue(candidate: AudioSyncReference): List<Triple<Long, Long, String>> {
        var attempt = 0
        while (true) {
            try {
                val body = downloadSubtitle(candidate)
                return dialogueOf(body, candidate.url)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                val throttled = error.message.orEmpty().contains("429")
                if (!throttled || ++attempt > DOWNLOAD_RETRIES || released) {
                    log("reference download failed for ${candidate.url}: ${error.message}")
                    return emptyList()
                }
                delay(DOWNLOAD_RETRY_DELAY_MS * attempt)
            }
        }
    }

    private fun startPool(current: Session) {
        if (!enabled || released || session !== current) return
        if (synchronized(poolLock) { current.key in switchedAway }) return
        val language = SubtitleCandidatePool.languageKey(candidates.firstOrNull { it.url == current.key }?.language)
            ?: return
        val alternatives = candidates
            .filter { it.url != current.key && SubtitleCandidatePool.languageKey(it.language) == language }
            .distinctBy { it.url }
            .take(MAX_ALTERNATIVES)
        if (alternatives.isEmpty()) return
        val active = synchronized(poolLock) {
            if (poolSession !== current) {
                poolCandidatesRequested.clear()
                poolSession = current
                pool = SubtitleCandidatePool(current.track, log).apply {
                    mediaDurationMs = this@SpotAudioSyncEngine.mediaDurationMs
                }
                log("testing ${alternatives.size} other $language subtitles against the audio")
            }
            pool
        } ?: return
        for (alternative in alternatives) {
            val shouldFetch = synchronized(poolLock) { poolCandidatesRequested.add(alternative.url) }
            if (!shouldFetch) continue
            fetchReference(alternative) { dialogue ->
                if (pool === active && active.addCandidate(alternative.url, dialogue)) {
                    poolVersion.incrementAndGet()
                }
            }
        }
    }

    private fun stopPool() {
        synchronized(poolLock) {
            pool = null
            poolSession = null
            poolCandidatesRequested.clear()
        }
    }

    private fun updatePool(current: Session) {
        val alternatives = pool ?: return
        if (session !== current || (model != null && !estimated)) return
        val winner = alternatives.update(timeline, audioSyncNanoTime() / 1_000_000L) ?: return
        if (session !== current || !enabled || released) return
        if (winner.chosen) {
            stopPool()
            current.tracker.adopt(winner.model)
            model = winner.model
            estimated = false
            log("LOCK of the chosen subtitle via ${winner.method}: ${winner.model}")
            notify(
                AudioSyncStatus.Synced(
                    offsetMs = winner.model.delayUsAt(playbackPositionMs * 1_000L) / 1_000L,
                    rateCorrected = winner.model.segments.first().scale != 1.0,
                ),
            )
            return
        }
        log("SWITCHING subtitle ${current.key} -> ${winner.key} via ${winner.method}: ${winner.model}")
        synchronized(poolLock) { switchedAway += current.key }
        stopPool()
        handover = Handover(winner.key, winner.model, winner.method)
        try {
            requestSwitch(winner.key)
        } catch (_: Throwable) {
        }
    }

    private fun adoptHandover(current: Session, handedOver: Handover) {
        current.tracker.adopt(handedOver.model)
        model = handedOver.model
        estimated = false
        log("adopted mapping of switched-to subtitle ${handedOver.model}")
        notify(
            AudioSyncStatus.Synced(
                offsetMs = handedOver.model.delayUsAt(playbackPositionMs * 1_000L) / 1_000L,
                rateCorrected = handedOver.model.segments.first().scale != 1.0,
            ),
        )
    }

    private fun scheduleAlignment() {
        val current = session ?: return
        if (!enabled || released) return
        val now = audioSyncNanoTime() / 1_000_000L
        val version = timeline.version
        val currentPoolVersion = poolVersion.get()
        val activePool = pool?.takeIf { it.hasPendingWork(version) }
        val interval = if (current.tracker.model == null) SEARCH_INTERVAL_MS else ALIGN_INTERVAL_MS
        val timelineDue = current !== lastAlignedSession || (version != lastAlignVersion && now - lastAlignAtMs >= interval)
        val poolDue = activePool != null && (
            (currentPoolVersion != lastPoolVersion && now - lastAlignAtMs >= SEARCH_INTERVAL_MS) ||
                now - lastAlignAtMs >= ALIGN_INTERVAL_MS
            )
        if (!timelineDue && !poolDue) return
        if (!alignRunning.compareAndSet(false, true)) return
        lastAlignedSession = current
        if (timelineDue) lastAlignVersion = version
        lastPoolVersion = currentPoolVersion
        lastAlignAtMs = now
        val position = playbackPositionMs
        scope.launch(serial) {
            try {
                align(current, position, runTracker = timelineDue)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                log("alignment failed: ${error.message}")
            } finally {
                alignRunning.set(false)
            }
        }
    }

    private fun align(current: Session, positionMs: Long, runTracker: Boolean) {
        if (runTracker) {
            val outcome = current.tracker.update(timeline, positionMs)
            if (session !== current) return
            when (outcome) {
                is AudioSyncTracker.Outcome.Provisional -> {
                    val first = model == null
                    model = outcome.model
                    estimated = true
                    log("provisional ${outcome.model}")
                    if (first) notify(AudioSyncStatus.Estimated(offsetMs = outcome.model.delayUsAt(positionMs * 1_000L) / 1_000L))
                }
                is AudioSyncTracker.Outcome.Retracted -> {
                    model = null
                    estimated = false
                    log("early estimate withdrawn")
                    notify(AudioSyncStatus.Withdrawn)
                }
                is AudioSyncTracker.Outcome.Locked -> {
                    stopPool()
                    model = outcome.model
                    estimated = false
                    log("LOCKED ${outcome.model}")
                    notify(
                        AudioSyncStatus.Synced(
                            offsetMs = outcome.model.delayUsAt(positionMs * 1_000L) / 1_000L,
                            rateCorrected = outcome.estimate.scale != 1.0,
                        ),
                    )
                }
                is AudioSyncTracker.Outcome.Refined -> {
                    model = outcome.model
                    log("refined ${outcome.model}")
                }
                is AudioSyncTracker.Outcome.Jumped -> {
                    model = outcome.model
                    log("jump detected ${outcome.model}")
                    notify(AudioSyncStatus.Adjusted(offsetMs = outcome.model.delayUsAt(positionMs * 1_000L) / 1_000L))
                }
                else -> Unit
            }
        }
        if (session !== current) return
        if (model == null || estimated) updatePool(current)
    }

    private fun maybeSampleSpots() {
        if (spotSamplingStarted.get()) return
        val url = sourceUrl ?: return
        val current = session ?: return
        if (!enabled || released || (model != null && !estimated)) return
        if (mediaDurationMs < MIN_SAMPLED_FILM_MS) return
        if (!spotSamplingStarted.compareAndSet(false, true)) return
        spotUnavailableReason?.let { reason ->
            log("audio sampling skipped: $reason")
            return
        }
        if (samplingMode == AudioSamplingMode.OFF) {
            log("audio sampling across the film is off")
            spotDeclined = true
            return
        }
        val headers = sourceHeaders
        scope.launch(Dispatchers.IO) { sampleSpots(url, headers, current) }
    }

    private fun sampleSpots(url: String, headers: Map<String, String>, current: Session) {
        val weights = loadVadWeights() ?: run {
            log("audio sampling skipped: speech detector weights unavailable")
            return
        }
        val high = samplingMode == AudioSamplingMode.HIGH && reader.isUnmetered()
        val spotCount = if (high) SPOT_COUNT else LOW_SPOT_COUNT
        val targetBytes = (if (high) TARGET_SPOT_BYTES else LOW_SPOT_BYTES) - spotBytesUsed
        val maxBytes = (if (high) MAX_SPOT_BYTES else LOW_SPOT_BYTES) - spotBytesUsed
        if (targetBytes < MIN_RESUMED_SPOT_BYTES) {
            log("audio sampling budget for this stream is spent")
            return
        }
        val analyzer = SpeechAnalyzer(SileroVad(weights), timeline)
        var planned = 0
        var sampled = 0
        try {
            val tracks = listOf(current.track)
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
                log("audio sampling skipped: no suitable dialogue spots")
                return
            }
            log("sampling audio at ${spots.map { it / 1_000 }}s")
            val request = AudioSyncSpotRequest(
                url = url,
                headers = headers,
                spotsMs = spots,
                spotMs = SPOT_MS,
                targetBytes = targetBytes,
                maxBytes = maxBytes,
                minSpotMs = MIN_SPOT_AUDIO_MS,
                audioLanguage = audioLanguage,
            )
            val result = reader.read(
                request,
                object : AudioSyncSpotSink {
                    override fun isCancelled(): Boolean =
                        released || !enabled || sourceUrl != url || session == null || (model != null && !estimated)

                    override fun onPcm(samples: FloatArray, count: Int, sampleRate: Int, timeUs: Long) {
                        analyzer.accept(samples, count, sampleRate, timeUs)
                    }

                    override fun onSpotEnd() = Unit
                },
            )
            sampled = result.sampled
            spotBytesUsed += result.bytes
            log("sampled ${result.sampled} spots, ${result.bytes / 1_000_000} MB, failure=${result.failure}")
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            log("audio sampling failed: ${error.message}")
        }
        val cutShort = sampled < planned && session !== current && sourceUrl == url &&
            !released && enabled && (model == null || estimated)
        if (cutShort && spotRestarts.incrementAndGet() <= MAX_SPOT_RESTARTS) {
            log("audio sampling cut short by a subtitle change ($sampled of $planned spots); resuming for the next subtitle")
            spotSamplingStarted.set(false)
        }
    }

    private fun notify(status: AudioSyncStatus) {
        try {
            onStatus(status)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val MIN_TRACK_CUES = 20
        private const val ALIGN_INTERVAL_MS = 8_000L
        private const val SEARCH_INTERVAL_MS = 3_000L
        private const val MAX_ALTERNATIVES = 12
        private const val DOWNLOAD_RETRIES = 3
        private const val DOWNLOAD_RETRY_DELAY_MS = 1_500L
        private const val SPOT_COUNT = 4
        private const val LOW_SPOT_COUNT = 3
        private const val SPOT_MS = 30_000L
        private const val TARGET_SPOT_BYTES = 150L * 1_000_000L
        private const val MAX_SPOT_BYTES = 400L * 1_000_000L
        private const val LOW_SPOT_BYTES = 75L * 1_000_000L
        private const val MIN_RESUMED_SPOT_BYTES = 10L * 1_000_000L
        private const val MAX_SPOT_RESTARTS = 2
        private const val MIN_SPOT_AUDIO_MS = 8_000L
        private const val MIN_SAMPLED_FILM_MS = 20 * 60_000L
        private const val RESUME_THRESHOLD_MS = 10 * 60_000L
        private val UNKNOWN_LANGUAGES = setOf("und", "mul", "zxx", "mis", "unknown")

        fun languageKey(language: String?): String? {
            val value = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it !in UNKNOWN_LANGUAGES }
                ?: return null
            return value.substringBefore('-').substringBefore('_')
        }

        fun dialogueOf(body: String, url: String): List<Triple<Long, Long, String>> =
            AutoSyncSubtitleCueParser.parse(body, url).map { Triple(it.startTimeMs, it.endTimeMs, it.text) }

        private fun isPlaylistUrl(url: String): Boolean {
            val path = urlPath(url)
            return path.endsWith(".m3u8") || path.endsWith(".mpd")
        }

        private fun urlPath(url: String): String {
            val afterScheme = url.indexOf("://").let { if (it >= 0) url.substring(it + 3) else url }
            val pathStart = afterScheme.indexOf('/')
            if (pathStart < 0) return ""
            val pathWithQuery = afterScheme.substring(pathStart)
            val end = pathWithQuery.indexOfFirst { it == '?' || it == '#' }
            return (if (end >= 0) pathWithQuery.substring(0, end) else pathWithQuery).lowercase()
        }
    }
}
