package com.nuvio.tv.ui.screens.player.autosync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncDiagnosticsFormatter
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncPhase
import com.nuvio.tv.ui.screens.player.audiosync.SubtitleSyncStatus
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The add-on subtitle whose on-screen timing AutoSync corrected or confirmed. Cleared whenever
 * the sidecar starts or stops a subtitle, since that renders the original timing again.
 */
internal object AutoSyncSyncedSubtitle {
    private val _url = MutableStateFlow<String?>(null)
    val url: StateFlow<String?> = _url.asStateFlow()

    fun mark(subtitleUrl: String) {
        _url.value = subtitleUrl
    }

    fun clear() {
        _url.value = null
    }
}

/** Compact live AutoSync / Audio Sync badge for the selected add-on subtitle. */
@Composable
internal fun AutoSyncedChip(subtitleUrl: String, selected: Boolean) {
    if (!selected) return
    val syncedUrl by AutoSyncSyncedSubtitle.url.collectAsState()
    val snapshot by SubtitleSyncStatus.uiSnapshot.collectAsState()
    val phase = snapshot?.takeIf { it.subtitleUrl == subtitleUrl }?.phase

    val label: String
    val isWarning: Boolean
    val isFailure: Boolean
    when (phase) {
        SubtitleSyncPhase.CheckingRef -> {
            label = stringResource(R.string.audio_sync_badge_checking)
            isWarning = false
            isFailure = false
        }
        is SubtitleSyncPhase.SyncedByRef -> {
            label = if (!phase.sourceLabel.isNullOrBlank()) {
                stringResource(R.string.autosync_label_synced_source, phase.sourceLabel)
            } else {
                stringResource(R.string.autosync_label_synced)
            }
            isWarning = false
            isFailure = false
        }
        is SubtitleSyncPhase.ManualSynced -> {
            label = phase.label
            isWarning = false
            isFailure = false
        }
        SubtitleSyncPhase.AudioListening -> {
            label = stringResource(R.string.audio_sync_badge_listening)
            isWarning = false
            isFailure = false
        }
        is SubtitleSyncPhase.AudioEstimated -> {
            label = stringResource(
                R.string.audio_sync_badge_estimated,
                SubtitleSyncDiagnosticsFormatter.formatOffsetMs(phase.offsetMs),
            )
            isWarning = true
            isFailure = false
        }
        is SubtitleSyncPhase.AudioSynced -> {
            label = stringResource(
                R.string.audio_sync_badge_synced,
                SubtitleSyncDiagnosticsFormatter.formatOffsetMs(phase.offsetMs),
            )
            isWarning = false
            isFailure = false
        }
        is SubtitleSyncPhase.AudioAdjusted -> {
            label = stringResource(
                R.string.audio_sync_badge_adjusted,
                SubtitleSyncDiagnosticsFormatter.formatOffsetMs(phase.offsetMs),
            )
            isWarning = false
            isFailure = false
        }
        is SubtitleSyncPhase.AudioLiveOnly -> {
            label = stringResource(R.string.audio_sync_badge_live_only)
            isWarning = true
            isFailure = false
        }
        is SubtitleSyncPhase.AudioNoSignal -> {
            label = stringResource(R.string.audio_sync_badge_no_signal)
            isWarning = true
            isFailure = false
        }
        is SubtitleSyncPhase.Failed -> {
            label = stringResource(R.string.audio_sync_badge_failed)
            isWarning = false
            isFailure = true
        }
        is SubtitleSyncPhase.Unsupported -> {
            label = stringResource(R.string.audio_sync_badge_unsupported)
            isWarning = true
            isFailure = false
        }
        SubtitleSyncPhase.Disabled -> {
            label = stringResource(R.string.audio_sync_badge_disabled)
            isWarning = true
            isFailure = false
        }
        null -> {
            if (syncedUrl != subtitleUrl) return
            label = stringResource(R.string.autosync_label_synced)
            isWarning = false
            isFailure = false
        }
    }

    val backgroundColor = when {
        isFailure -> Color(0xFFE53935).copy(alpha = 0.24f)
        isWarning -> Color(0xFFFFB300).copy(alpha = 0.22f)
        else -> NuvioTheme.colors.OnSecondary.copy(alpha = 0.14f)
    }
    val contentColor = when {
        isFailure -> Color(0xFFFFCDD2)
        isWarning -> Color(0xFFFFE082)
        else -> NuvioTheme.colors.OnSecondary.copy(alpha = 0.92f)
    }

    Row(
        modifier = Modifier
            .background(backgroundColor, RoundedCornerShape(999.dp))
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Default.Sync,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Compact 1–2 line technical diagnostic note shown under the selected add-on subtitle. */
@Composable
internal fun AutoSyncDiagnosticLine(
    subtitleUrl: String,
    selected: Boolean,
    color: Color,
) {
    if (!selected) return
    val snapshot by SubtitleSyncStatus.uiSnapshot.collectAsState()
    val detail = snapshot?.takeIf { it.subtitleUrl == subtitleUrl }?.detailLine
        ?.takeIf { it.isNotBlank() }
        ?: return

    Text(
        text = detail,
        style = MaterialTheme.typography.labelSmall,
        color = color.copy(alpha = 0.85f),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
