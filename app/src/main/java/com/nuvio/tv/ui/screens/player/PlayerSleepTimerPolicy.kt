package com.nuvio.tv.ui.screens.player

import java.util.Locale

enum class SleepTimerMode(val durationMinutes: Int?) {
    OFF(null),
    MIN_15(15),
    MIN_30(30),
    MIN_45(45),
    MIN_60(60),
    END_OF_EPISODE(null),
}

data class SleepTimerSnapshot(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val deadlineElapsedMs: Long? = null,
    val remainingMs: Long? = null,
    val warningVisible: Boolean = false,
    val expired: Boolean = false,
) {
    val isArmed: Boolean
        get() = mode != SleepTimerMode.OFF && !expired
}

object PlayerSleepTimerPolicy {
    const val WARNING_THRESHOLD_MS = 30_000L
    const val EXTEND_INCREMENT_MS = 15L * 60_000L

    private val LIVE_MODES = listOf(
        SleepTimerMode.OFF,
        SleepTimerMode.MIN_15,
        SleepTimerMode.MIN_30,
        SleepTimerMode.MIN_45,
        SleepTimerMode.MIN_60,
    )

    private val VOD_MODES = LIVE_MODES + SleepTimerMode.END_OF_EPISODE

    fun availableModes(isLive: Boolean): List<SleepTimerMode> =
        if (isLive) LIVE_MODES else VOD_MODES

    fun arm(
        mode: SleepTimerMode,
        nowElapsedMs: Long,
        isLive: Boolean,
    ): SleepTimerSnapshot {
        if (mode == SleepTimerMode.OFF) return SleepTimerSnapshot()
        if (mode == SleepTimerMode.END_OF_EPISODE) {
            return if (isLive) {
                SleepTimerSnapshot()
            } else {
                SleepTimerSnapshot(mode = SleepTimerMode.END_OF_EPISODE)
            }
        }
        val durationMs = (mode.durationMinutes ?: 0).toLong() * 60_000L
        return SleepTimerSnapshot(
            mode = mode,
            deadlineElapsedMs = nowElapsedMs + durationMs,
            remainingMs = durationMs,
            warningVisible = false,
            expired = false,
        )
    }

    fun evaluateTick(
        snapshot: SleepTimerSnapshot,
        nowElapsedMs: Long,
    ): SleepTimerSnapshot {
        if (snapshot.mode == SleepTimerMode.OFF || snapshot.mode == SleepTimerMode.END_OF_EPISODE) {
            return snapshot
        }
        val deadline = snapshot.deadlineElapsedMs ?: return SleepTimerSnapshot()
        val remaining = (deadline - nowElapsedMs).coerceAtLeast(0L)
        return snapshot.copy(
            remainingMs = remaining,
            warningVisible = remaining in 1L..WARNING_THRESHOLD_MS,
            expired = remaining == 0L,
        )
    }

    fun evaluateEndOfEpisode(
        snapshot: SleepTimerSnapshot,
        remainingEpisodeMs: Long?,
        playbackEnded: Boolean,
    ): SleepTimerSnapshot {
        if (snapshot.mode != SleepTimerMode.END_OF_EPISODE) return snapshot
        if (playbackEnded) {
            return snapshot.copy(
                remainingMs = 0L,
                warningVisible = false,
                expired = true,
            )
        }
        val safeRemaining = remainingEpisodeMs?.coerceAtLeast(0L)
        return snapshot.copy(
            remainingMs = safeRemaining,
            warningVisible = safeRemaining != null && safeRemaining in 1L..WARNING_THRESHOLD_MS,
            expired = false,
        )
    }

    fun extendBy15Min(
        snapshot: SleepTimerSnapshot,
        nowElapsedMs: Long,
    ): SleepTimerSnapshot {
        if (snapshot.mode == SleepTimerMode.OFF) return SleepTimerSnapshot()
        if (snapshot.mode == SleepTimerMode.END_OF_EPISODE) {
            val newDeadline = nowElapsedMs + EXTEND_INCREMENT_MS
            return SleepTimerSnapshot(
                mode = SleepTimerMode.MIN_15,
                deadlineElapsedMs = newDeadline,
                remainingMs = EXTEND_INCREMENT_MS,
                warningVisible = false,
                expired = false,
            )
        }
        val base = maxOf(snapshot.deadlineElapsedMs ?: nowElapsedMs, nowElapsedMs)
        val newDeadline = base + EXTEND_INCREMENT_MS
        val remaining = (newDeadline - nowElapsedMs).coerceAtLeast(0L)
        return snapshot.copy(
            deadlineElapsedMs = newDeadline,
            remainingMs = remaining,
            warningVisible = false,
            expired = false,
        )
    }

    fun formatRemainingCompact(remainingMs: Long?): String {
        if (remainingMs == null) return ""
        val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return if (minutes >= 60L) {
            val hours = minutes / 60L
            val remMin = minutes % 60L
            String.format(Locale.US, "%dh%02dm", hours, remMin)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}
