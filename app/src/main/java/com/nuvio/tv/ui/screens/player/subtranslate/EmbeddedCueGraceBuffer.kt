package com.nuvio.tv.ui.screens.player.subtranslate

/**
 * Non-blocking grace buffer for embedded subtitle translation.
 *
 * When translation is ready (e.g. ML Kit model already downloaded or Gemini key active),
 * newly arrived uncached cues are withheld for up to [graceMs] (default 300 ms) so English
 * does not flash briefly before Indonesian replaces it. If translation finishes within the
 * window, Indonesian is rendered directly with zero flicker; if it takes longer, the raw
 * cues render as a fallback and still upgrade as soon as translation completes.
 */
internal class EmbeddedCueGraceBuffer<T>(
    private val graceMs: Long = DEFAULT_GRACE_MS,
) {
    interface TimerHandle {
        fun cancel()
    }

    private val lock = Any()
    private var generation: Long = 0L
    private var pendingGeneration: Long = -1L
    private var pendingCues: List<T> = emptyList()
    private var fallbackRendered: Boolean = false
    private var completed: Boolean = true
    private var activeTimer: TimerHandle? = null

    fun onIncomingCues(
        cues: List<T>,
        isReadyForGrace: Boolean,
        extractText: (T) -> String?,
        lookupCached: (String) -> String?,
        buildWithText: (T, String) -> T,
        requestTranslation: (String) -> Unit,
        scheduleFallback: (delayMs: Long, fire: () -> Unit) -> TimerHandle,
        onRenderCues: (List<T>) -> Unit,
    ): List<T> {
        val gen: Long
        var oldTimer: TimerHandle?
        synchronized(lock) {
            gen = ++generation
            oldTimer = activeTimer
            activeTimer = null
            pendingCues = emptyList()
            pendingGeneration = -1L
            fallbackRendered = false
            completed = true
        }
        oldTimer?.cancel()

        if (cues.isEmpty()) {
            return emptyList()
        }

        val missingTexts = LinkedHashSet<String>()
        val resolvedNow = ArrayList<T>(cues.size)
        var anyChanged = false
        for (cue in cues) {
            val raw = extractText(cue)
            if (raw.isNullOrBlank()) {
                resolvedNow += cue
                continue
            }
            val translated = lookupCached(raw)
            if (translated != null) {
                resolvedNow += if (translated != raw) {
                    anyChanged = true
                    buildWithText(cue, translated)
                } else {
                    cue
                }
            } else {
                missingTexts += raw
                resolvedNow += cue
            }
        }

        if (missingTexts.isEmpty()) {
            return if (anyChanged) resolvedNow else cues
        }

        for (raw in missingTexts) {
            requestTranslation(raw)
        }

        if (!isReadyForGrace) {
            return if (anyChanged) resolvedNow else cues
        }

        synchronized(lock) {
            if (generation != gen) return emptyList()
            pendingGeneration = gen
            pendingCues = cues
            fallbackRendered = false
            completed = false
        }

        val timer = scheduleFallback(graceMs) {
            val toRender: List<T>? = synchronized(lock) {
                if (generation != gen || pendingGeneration != gen || completed) {
                    null
                } else {
                    fallbackRendered = true
                    resolveWithCache(pendingCues, extractText, lookupCached, buildWithText).cues
                }
            }
            if (toRender != null) {
                onRenderCues(toRender)
            }
        }
        synchronized(lock) {
            if (generation == gen && !completed) {
                activeTimer = timer
            } else {
                timer.cancel()
            }
        }
        return emptyList()
    }

    fun onTranslationAvailable(
        extractText: (T) -> String?,
        lookupCached: (String) -> String?,
        buildWithText: (T, String) -> T,
        onRenderCues: (List<T>) -> Unit,
    ) {
        var timerToCancel: TimerHandle? = null
        val toRender: List<T>? = synchronized(lock) {
            if (completed || pendingCues.isEmpty()) return
            val (resolved, allTranslated, anyTranslated) = resolveWithCache(
                pendingCues,
                extractText,
                lookupCached,
                buildWithText,
            )
            when {
                allTranslated -> {
                    completed = true
                    timerToCancel = activeTimer
                    activeTimer = null
                    resolved
                }
                fallbackRendered && anyTranslated -> resolved
                else -> null
            }
        }
        timerToCancel?.cancel()
        if (toRender != null) {
            onRenderCues(toRender)
        }
    }

    fun reset() {
        val timerToCancel: TimerHandle?
        synchronized(lock) {
            generation++
            timerToCancel = activeTimer
            activeTimer = null
            pendingCues = emptyList()
            pendingGeneration = -1L
            fallbackRendered = false
            completed = true
        }
        timerToCancel?.cancel()
    }

    private data class ResolveResult<T>(
        val cues: List<T>,
        val allTranslated: Boolean,
        val anyTranslated: Boolean,
    )

    private fun resolveWithCache(
        cues: List<T>,
        extractText: (T) -> String?,
        lookupCached: (String) -> String?,
        buildWithText: (T, String) -> T,
    ): ResolveResult<T> {
        var allTranslated = true
        var anyTranslated = false
        val out = ArrayList<T>(cues.size)
        for (cue in cues) {
            val raw = extractText(cue)
            if (raw.isNullOrBlank()) {
                out += cue
                continue
            }
            val translated = lookupCached(raw)
            if (translated != null) {
                anyTranslated = true
                out += if (translated != raw) buildWithText(cue, translated) else cue
            } else {
                allTranslated = false
                out += cue
            }
        }
        return ResolveResult(out, allTranslated, anyTranslated)
    }

    companion object {
        const val DEFAULT_GRACE_MS = 300L
    }
}
