package com.nuvio.tv.ui.screens.player.audiosync

import androidx.compose.runtime.Immutable
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncAnalysisOutcome
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface SubtitleSyncPhase {
    data object CheckingRef : SubtitleSyncPhase
    data class SyncedByRef(val offsetMs: Long?, val sourceLabel: String? = null) : SubtitleSyncPhase
    data class ManualSynced(val label: String) : SubtitleSyncPhase
    data object AudioListening : SubtitleSyncPhase
    data class AudioEstimated(val offsetMs: Long) : SubtitleSyncPhase
    data class AudioSynced(val offsetMs: Long, val rateCorrected: Boolean) : SubtitleSyncPhase
    data class AudioAdjusted(val offsetMs: Long) : SubtitleSyncPhase
    data class AudioLiveOnly(val mimeType: String) : SubtitleSyncPhase
    data class AudioNoSignal(val elapsedSec: Int) : SubtitleSyncPhase
    data class Failed(val reasonCode: String) : SubtitleSyncPhase
    data class Unsupported(val reasonCode: String) : SubtitleSyncPhase
    data object Disabled : SubtitleSyncPhase
}

/**
 * Lightweight, immutable UI snapshot for the currently selected add-on subtitle.
 * Diagnostic text never includes debrid URLs, auth tokens, or subtitle contents.
 */
@Immutable
internal data class SubtitleSyncUiSnapshot(
    val subtitleUrl: String,
    val engineLabel: String,
    val phase: SubtitleSyncPhase,
    val detailLine: String? = null,
)

/** Latest published status and UI diagnostics of AutoSync + on-device Audio Sync. */
internal object SubtitleSyncStatus {
    private val _status = MutableStateFlow<AudioSyncStatus?>(null)
    val status: StateFlow<AudioSyncStatus?> = _status.asStateFlow()

    private val _uiSnapshot = MutableStateFlow<SubtitleSyncUiSnapshot?>(null)
    val uiSnapshot: StateFlow<SubtitleSyncUiSnapshot?> = _uiSnapshot.asStateFlow()

    fun publish(status: AudioSyncStatus?) {
        _status.value = status
    }

    fun publishUiSnapshot(snapshot: SubtitleSyncUiSnapshot?) {
        _uiSnapshot.value = snapshot
    }

    fun clearUiSnapshot() {
        _uiSnapshot.value = null
    }

    fun clearUiSnapshotIfDifferent(subtitleUrl: String) {
        val current = _uiSnapshot.value
        if (current != null && current.subtitleUrl != subtitleUrl) {
            _uiSnapshot.value = null
        }
    }

    fun clear(clearUi: Boolean = true) {
        _status.value = null
        if (clearUi) {
            _uiSnapshot.value = null
        }
    }
}

internal const val AUDIO_NO_SIGNAL_THRESHOLD_MS = 15_000L

/** Early detection when playback advances with zero decoded/playback audio reaching VAD. */
internal fun shouldReportNoAudioSignal(
    isPlayingElapsedMs: Long,
    decodedMs: Long,
    playbackMs: Long,
    analysedSeconds: Double,
    alreadyReported: Boolean,
    isModelConfirmed: Boolean,
    thresholdMs: Long = AUDIO_NO_SIGNAL_THRESHOLD_MS,
): Boolean {
    if (alreadyReported || isModelConfirmed) return false
    if (isPlayingElapsedMs < thresholdMs) return false
    return decodedMs <= 0L && playbackMs <= 0L && analysedSeconds <= 0.0
}

internal object SubtitleSyncDiagnosticsFormatter {
    fun shortRefOutcome(outcome: AutoSyncAnalysisOutcome?): String = when (outcome) {
        AutoSyncAnalysisOutcome.NO_SUBTITLE_TRACKS -> "tidak ada"
        AutoSyncAnalysisOutcome.NO_USABLE_REFERENCE -> "tak terbaca"
        AutoSyncAnalysisOutcome.NO_FIT -> "tak cocok"
        AutoSyncAnalysisOutcome.INCONCLUSIVE -> "ragu"
        AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE -> "sub gagal"
        null -> "-"
    }

    fun formatOffsetMs(offsetMs: Long): String {
        val absMs = abs(offsetMs)
        val sign = if (offsetMs > 0L) "+" else if (offsetMs < 0L) "-" else ""
        return if (absMs >= 1_000L) {
            val tenths = (absMs / 100.0).roundToInt()
            "$sign${tenths / 10}.${tenths % 10}s"
        } else {
            "$sign${absMs}ms"
        }
    }

    fun buildAudioDetailLine(
        engineLabel: String,
        refOutcome: AutoSyncAnalysisOutcome?,
        diag: AudioSubtitleSyncController.LiveDiagnostics,
        extraNote: String? = null,
    ): String {
        val parts = mutableListOf<String>()
        parts += engineLabel
        if (refOutcome != null) {
            parts += "Ref: ${shortRefOutcome(refOutcome)}"
        }
        parts += "Dec: ${diag.decoderName}"
        val analysedSec = diag.analysedSeconds.roundToInt()
        val speechSec = diag.speechSeconds.roundToInt()
        parts += "Audio: ${analysedSec}s (dialog ${speechSec}s)"
        if (!extraNote.isNullOrBlank()) {
            parts += extraNote
        }
        val err = diag.lastError?.trim()?.takeIf { it.isNotEmpty() }
        if (err != null) {
            val clipped = if (err.length > 40) err.take(37) + "..." else err
            parts += "err=$clipped"
        }
        return parts.joinToString(" • ")
    }

    fun buildStaticDetailLine(
        engineLabel: String,
        refOutcome: AutoSyncAnalysisOutcome?,
        note: String,
    ): String {
        val parts = mutableListOf(engineLabel)
        if (refOutcome != null) {
            parts += "Ref: ${shortRefOutcome(refOutcome)}"
        }
        if (note.isNotBlank()) {
            parts += note
        }
        return parts.joinToString(" • ")
    }
}

internal enum class AudioSyncFailureFallbackAction {
    TRY_NEXT_PRIMARY_ADDON,
    TRY_SECONDARY_LANGUAGE,
    NONE,
}

internal fun decideAudioSyncFailureFallback(
    isStartupSearch: Boolean,
    audioFailed: Boolean,
    audioNoSignal: Boolean,
    hasPrimaryFailoverCallback: Boolean,
    selectedUrlAlreadyFailed: Boolean,
    secondaryAlreadyAttempted: Boolean,
): AudioSyncFailureFallbackAction {
    if (!isStartupSearch || (!audioFailed && !audioNoSignal)) {
        return AudioSyncFailureFallbackAction.NONE
    }
    if (hasPrimaryFailoverCallback && !selectedUrlAlreadyFailed) {
        return AudioSyncFailureFallbackAction.TRY_NEXT_PRIMARY_ADDON
    }
    if (!secondaryAlreadyAttempted) {
        return AudioSyncFailureFallbackAction.TRY_SECONDARY_LANGUAGE
    }
    return AudioSyncFailureFallbackAction.NONE
}

internal enum class AutoSyncToastKind {
    AUDIO_TAKEOVER,
    MPV_UNSUPPORTED,
    AUDIO_SYNC_OFF,
    NO_FIT,
    SUBTITLE_UNAVAILABLE,
    AUDIO_SYNCED,
    AUDIO_NO_SIGNAL,
}

internal object AutoSyncToastPolicy {
    fun decideFailureOrTakeoverToast(
        outcome: AutoSyncAnalysisOutcome?,
        engineIsMpv: Boolean,
        audioSyncEnabled: Boolean,
        tookOverWithAudio: Boolean,
    ): AutoSyncToastKind? {
        if (outcome == AutoSyncAnalysisOutcome.SUBTITLE_UNAVAILABLE) {
            return AutoSyncToastKind.SUBTITLE_UNAVAILABLE
        }
        if (tookOverWithAudio) return AutoSyncToastKind.AUDIO_TAKEOVER
        if (engineIsMpv) {
            return if (outcome == AutoSyncAnalysisOutcome.NO_FIT) {
                AutoSyncToastKind.NO_FIT
            } else {
                AutoSyncToastKind.MPV_UNSUPPORTED
            }
        }
        if (!audioSyncEnabled) {
            return if (outcome == AutoSyncAnalysisOutcome.NO_FIT) {
                AutoSyncToastKind.NO_FIT
            } else {
                AutoSyncToastKind.AUDIO_SYNC_OFF
            }
        }
        return if (outcome == AutoSyncAnalysisOutcome.NO_FIT) AutoSyncToastKind.NO_FIT else null
    }
}

/** Prevents toast spam per controller, stream URL, subtitle URL, and toast kind. */
internal object AutoSyncToastDeduplicator {
    private val lock = Any()
    private val emittedByOwner = WeakHashMap<Any, Pair<String, MutableSet<String>>>()

    fun shouldEmit(owner: Any, streamUrl: String, subtitleUrl: String, kind: AutoSyncToastKind): Boolean =
        synchronized(lock) {
            val current = emittedByOwner[owner]
            val set = if (current != null && current.first == streamUrl) {
                current.second
            } else {
                mutableSetOf<String>().also { emittedByOwner[owner] = streamUrl to it }
            }
            val key = "${subtitleUrl.hashCode()}:${kind.name}"
            set.add(key)
        }

    fun clear(owner: Any) {
        synchronized(lock) { emittedByOwner.remove(owner) }
    }
}
