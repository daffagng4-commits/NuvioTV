package com.nuvio.tv.ui.screens.player.subtranslate

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates windowed, text-keyed hybrid subtitle translation (`Gemini Flash` -> `ML Kit`).
 *
 * Strictly decoupled from subtitle timing / AutoSync: cache keys are `(subtitleKey, normalizedSourceText)`,
 * so shifting cue timestamps via AutoSync, Audio Sync, or Tap-to-Sync never invalidates cached translations.
 */
internal class HybridSubtitleTranslationCoordinator(
    private val geminiTranslator: SubtitleBatchTranslator?,
    private val mlKitTranslator: SubtitleBatchTranslator,
    private val hasGeminiKey: () -> Boolean,
    private val diskCacheDir: File? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onStatusChanged: (SubtitleTranslateUiSnapshot?) -> Unit = { SubtitleTranslateStatus.publish(it) },
    private val onTranslationUpdated: () -> Unit = {},
) {
    private val gson = Gson()
    private val cacheMapType = object : TypeToken<Map<String, String>>() {}.type
    private val memoryCache = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()
    private val inFlightLiveKeys = ConcurrentHashMap.newKeySet<String>()
    private val revisionCounter = AtomicLong(0L)

    @Volatile
    private var activeSubtitleKey: String? = null

    @Volatile
    private var focusPositionMs: Long = 0L

    @Volatile
    private var geminiCooldownUntilMs: Long = 0L

    @Volatile
    private var geminiInvalidForSession: Boolean = false

    private var sessionJob: Job? = null

    fun lookup(subtitleKey: String, rawText: String): String? {
        val normalized = SubtitleTranslatePolicy.normalizeSourceText(rawText)
        if (normalized.isEmpty()) return null
        return memoryCache[subtitleKey]?.get(normalized)
    }

    fun revision(): Long = revisionCounter.get()

    fun resetGeminiSessionState() {
        geminiCooldownUntilMs = 0L
        geminiInvalidForSession = false
    }

    fun onPositionOrSeek(positionMs: Long) {
        if (positionMs >= 0L) {
            focusPositionMs = positionMs
        }
    }

    fun startWindowedSession(
        scope: CoroutineScope,
        subtitleKey: String,
        sourceLanguage: String?,
        cues: List<SubtitleTranslateCue>,
        initialPositionMs: Long,
    ) {
        cancelSession(clearStatus = false)
        if (SubtitleTranslatePolicy.isIndonesianLanguage(sourceLanguage)) {
            onStatusChanged(
                SubtitleTranslateUiSnapshot(
                    subtitleKey = subtitleKey,
                    enabled = false,
                    state = SubtitleTranslateState.Idle,
                ),
            )
            return
        }

        val uniqueByText = LinkedHashMap<String, SubtitleTranslateCue>(cues.size)
        for (cue in cues) {
            val normalized = SubtitleTranslatePolicy.normalizeSourceText(cue.text)
            if (normalized.isEmpty()) continue
            val existing = uniqueByText[normalized]
            if (existing == null || cue.startMs < existing.startMs) {
                uniqueByText[normalized] = cue.copy(text = normalized)
            }
        }
        if (uniqueByText.isEmpty()) {
            onStatusChanged(
                SubtitleTranslateUiSnapshot(
                    subtitleKey = subtitleKey,
                    enabled = false,
                    state = SubtitleTranslateState.Idle,
                ),
            )
            return
        }

        activeSubtitleKey = subtitleKey
        focusPositionMs = initialPositionMs.coerceAtLeast(0L)
        val cache = loadOrCreateCache(subtitleKey)
        val totalUnique = uniqueByText.size

        val alreadyCached = uniqueByText.keys.count { cache.containsKey(it) }
        if (alreadyCached == totalUnique) {
            val initialEngine = if (canUseGeminiNow()) TranslateEngineKind.GEMINI else TranslateEngineKind.ML_KIT
            onStatusChanged(
                SubtitleTranslateUiSnapshot(
                    subtitleKey = subtitleKey,
                    enabled = true,
                    state = SubtitleTranslateState.Active(initialEngine, totalUnique, totalUnique),
                ),
            )
            onTranslationUpdated()
            return
        }

        sessionJob = scope.launch(ioDispatcher) {
            var lastEngine = if (canUseGeminiNow()) TranslateEngineKind.GEMINI else TranslateEngineKind.ML_KIT
            onStatusChanged(
                SubtitleTranslateUiSnapshot(
                    subtitleKey = subtitleKey,
                    enabled = true,
                    state = SubtitleTranslateState.Translating(
                        engine = lastEngine,
                        progressPct = (alreadyCached * 100) / totalUnique,
                    ),
                ),
            )

            while (isActive && activeSubtitleKey == subtitleKey) {
                val pending = uniqueByText.values.filter { !cache.containsKey(it.text) }
                if (pending.isEmpty()) {
                    onStatusChanged(
                        SubtitleTranslateUiSnapshot(
                            subtitleKey = subtitleKey,
                            enabled = true,
                            state = SubtitleTranslateState.Active(lastEngine, totalUnique, totalUnique),
                        ),
                    )
                    break
                }

                val batch = selectPriorityBatch(pending, focusPositionMs, batchSize)
                val items = batch.map { it.index to it.text }
                val outcome = translateBatchHybrid(subtitleKey, sourceLanguage, items)
                if (!isActive || activeSubtitleKey != subtitleKey) break

                when (outcome) {
                    is BatchTranslateResult.Success -> {
                        lastEngine = outcome.engine
                        val idToSource = batch.associateBy({ it.index }, { it.text })
                        var added = 0
                        outcome.translations.forEach { (id, translated) ->
                            val sourceText = idToSource[id] ?: return@forEach
                            if (translated.isNotBlank()) {
                                cache[sourceText] = translated
                                added++
                            }
                        }
                        if (added > 0) {
                            revisionCounter.incrementAndGet()
                            saveDiskCache(subtitleKey, cache)
                            onTranslationUpdated()
                        }
                        val done = uniqueByText.keys.count { cache.containsKey(it) }
                        val pct = ((done * 100) / totalUnique).coerceIn(0, 100)
                        onStatusChanged(
                            SubtitleTranslateUiSnapshot(
                                subtitleKey = subtitleKey,
                                enabled = true,
                                state = if (done >= totalUnique) {
                                    SubtitleTranslateState.Active(lastEngine, done, totalUnique)
                                } else {
                                    SubtitleTranslateState.Translating(lastEngine, pct)
                                },
                            ),
                        )
                    }
                    is BatchTranslateResult.UnsupportedLanguage -> {
                        onStatusChanged(
                            SubtitleTranslateUiSnapshot(
                                subtitleKey = subtitleKey,
                                enabled = true,
                                state = SubtitleTranslateState.Unavailable(outcome.detail),
                            ),
                        )
                        break
                    }
                    is BatchTranslateResult.TransientError -> {
                        onStatusChanged(
                            SubtitleTranslateUiSnapshot(
                                subtitleKey = subtitleKey,
                                enabled = true,
                                state = SubtitleTranslateState.Unavailable(outcome.detail),
                            ),
                        )
                        break
                    }
                    is BatchTranslateResult.InvalidApiKey,
                    is BatchTranslateResult.RateLimited,
                    -> break
                }
            }
        }
    }

    fun translateLiveText(
        scope: CoroutineScope,
        subtitleKey: String,
        sourceLanguage: String?,
        rawText: String,
    ) {
        if (SubtitleTranslatePolicy.isIndonesianLanguage(sourceLanguage)) return
        val normalized = SubtitleTranslatePolicy.normalizeSourceText(rawText)
        if (normalized.isEmpty()) return
        val cache = loadOrCreateCache(subtitleKey)
        if (cache.containsKey(normalized)) return

        val flightKey = "$subtitleKey::$normalized"
        if (!inFlightLiveKeys.add(flightKey)) return
        activeSubtitleKey = subtitleKey

        scope.launch(ioDispatcher) {
            try {
                val outcome = translateBatchHybrid(
                    subtitleKey = subtitleKey,
                    sourceLanguage = sourceLanguage,
                    items = listOf(0 to normalized),
                )
                if (outcome is BatchTranslateResult.Success) {
                    val translated = outcome.translations[0]
                    if (!translated.isNullOrBlank()) {
                        cache[normalized] = translated
                        revisionCounter.incrementAndGet()
                        onTranslationUpdated()
                        onStatusChanged(
                            SubtitleTranslateUiSnapshot(
                                subtitleKey = subtitleKey,
                                enabled = true,
                                state = SubtitleTranslateState.ActiveLive(
                                    engine = outcome.engine,
                                    translatedLines = cache.size,
                                ),
                            ),
                        )
                    }
                } else if (outcome is BatchTranslateResult.UnsupportedLanguage) {
                    onStatusChanged(
                        SubtitleTranslateUiSnapshot(
                            subtitleKey = subtitleKey,
                            enabled = true,
                            state = SubtitleTranslateState.Unavailable(outcome.detail),
                        ),
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } finally {
                inFlightLiveKeys.remove(flightKey)
            }
        }
    }

    fun cancelSession(clearStatus: Boolean = true) {
        sessionJob?.cancel()
        sessionJob = null
        activeSubtitleKey = null
        if (clearStatus) {
            onStatusChanged(null)
        }
    }

    private suspend fun translateBatchHybrid(
        subtitleKey: String,
        sourceLanguage: String?,
        items: List<Pair<Int, String>>,
    ): BatchTranslateResult {
        if (canUseGeminiNow() && geminiTranslator != null) {
            val geminiResult = geminiTranslator.translateBatch(sourceLanguage, items)
            when (geminiResult) {
                is BatchTranslateResult.Success -> return geminiResult
                is BatchTranslateResult.RateLimited -> {
                    geminiCooldownUntilMs = nowMs() + geminiResult.retryAfterMs
                    onStatusChanged(
                        SubtitleTranslateUiSnapshot(
                            subtitleKey = subtitleKey,
                            enabled = true,
                            state = SubtitleTranslateState.FallbackToMlKit(geminiResult.detail),
                        ),
                    )
                }
                is BatchTranslateResult.InvalidApiKey -> {
                    geminiInvalidForSession = true
                    onStatusChanged(
                        SubtitleTranslateUiSnapshot(
                            subtitleKey = subtitleKey,
                            enabled = true,
                            state = SubtitleTranslateState.FallbackToMlKit(geminiResult.detail),
                        ),
                    )
                }
                is BatchTranslateResult.TransientError,
                is BatchTranslateResult.UnsupportedLanguage,
                -> {
                    onStatusChanged(
                        SubtitleTranslateUiSnapshot(
                            subtitleKey = subtitleKey,
                            enabled = true,
                            state = SubtitleTranslateState.FallbackToMlKit("Gemini sibuk, beralih ke ML Kit"),
                        ),
                    )
                }
            }
        }
        return mlKitTranslator.translateBatch(sourceLanguage, items)
    }

    private fun canUseGeminiNow(): Boolean =
        geminiTranslator != null &&
            hasGeminiKey() &&
            !geminiInvalidForSession &&
            nowMs() >= geminiCooldownUntilMs

    private fun selectPriorityBatch(
        pending: List<SubtitleTranslateCue>,
        focusMs: Long,
        limit: Int,
    ): List<SubtitleTranslateCue> {
        val windowStart = focusMs - WINDOW_BEHIND_MS
        val windowEnd = focusMs + WINDOW_AHEAD_MS
        return pending
            .sortedWith(
                compareBy<SubtitleTranslateCue> { cue ->
                    when {
                        cue.startMs in windowStart..windowEnd -> 0
                        cue.startMs > windowEnd -> 1
                        else -> 2
                    }
                }.thenBy { cue ->
                    when {
                        cue.startMs in windowStart..windowEnd -> abs(cue.startMs - focusMs)
                        cue.startMs > windowEnd -> cue.startMs
                        else -> -cue.startMs
                    }
                },
            )
            .take(limit.coerceAtLeast(1))
    }

    private fun loadOrCreateCache(subtitleKey: String): ConcurrentHashMap<String, String> =
        memoryCache.getOrPut(subtitleKey) {
            val map = ConcurrentHashMap<String, String>()
            val file = cacheFileFor(subtitleKey)
            if (file != null && file.exists()) {
                runCatching {
                    val raw = file.readText(Charsets.UTF_8)
                    val parsed: Map<String, String>? = gson.fromJson(raw, cacheMapType)
                    parsed?.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) map[k] = v }
                }
            }
            map
        }

    private fun saveDiskCache(subtitleKey: String, cache: Map<String, String>) {
        val file = cacheFileFor(subtitleKey) ?: return
        runCatching {
            file.parentFile?.mkdirs()
            if (cache.size <= MAX_DISK_CACHE_ENTRIES) {
                file.writeText(gson.toJson(cache), Charsets.UTF_8)
            }
        }
    }

    private fun cacheFileFor(subtitleKey: String): File? {
        val dir = diskCacheDir ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(subtitleKey.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(dir, "$hex.json")
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 30
        const val WINDOW_BEHIND_MS = 5_000L
        const val WINDOW_AHEAD_MS = 180_000L
        private const val MAX_DISK_CACHE_ENTRIES = 4_000
    }
}
