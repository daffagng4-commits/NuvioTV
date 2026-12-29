package com.nuvio.tv.ui.screens.player.subtranslate

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme

/** Compact live translation status pill displayed next to [AutoSyncedChip] for selected subtitles. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SubtitleTranslateBadge(
    subtitleKey: String?,
    selected: Boolean,
) {
    if (!selected || subtitleKey.isNullOrBlank()) return
    val snapshot by SubtitleTranslateStatus.uiSnapshot.collectAsState()
    val state = snapshot?.takeIf { it.subtitleKey == subtitleKey && it.enabled }?.state ?: return

    val (label, isWarning) = when (state) {
        SubtitleTranslateState.Idle -> return
        SubtitleTranslateState.DownloadingModel ->
            stringResource(R.string.sub_translate_badge_downloading) to true
        is SubtitleTranslateState.Translating -> when (state.engine) {
            TranslateEngineKind.GEMINI ->
                stringResource(R.string.sub_translate_badge_gemini_progress, state.progressPct) to false
            TranslateEngineKind.ML_KIT ->
                stringResource(R.string.sub_translate_badge_mlkit_progress, state.progressPct) to false
        }
        is SubtitleTranslateState.Active -> when (state.engine) {
            TranslateEngineKind.GEMINI ->
                stringResource(R.string.sub_translate_badge_gemini_active) to false
            TranslateEngineKind.ML_KIT ->
                stringResource(R.string.sub_translate_badge_mlkit_active) to false
        }
        is SubtitleTranslateState.FallbackToMlKit ->
            stringResource(R.string.sub_translate_badge_mlkit_active) to true
        is SubtitleTranslateState.Unavailable ->
            state.reason.take(28) to true
    }

    val backgroundColor = if (isWarning) {
        Color(0xFFFFB300).copy(alpha = 0.22f)
    } else {
        Color(0xFF3B82F6).copy(alpha = 0.26f)
    }
    val contentColor = if (isWarning) {
        Color(0xFFFFE082)
    } else {
        Color(0xFFDBEAFE)
    }

    Row(
        modifier = Modifier
            .background(backgroundColor, RoundedCornerShape(999.dp))
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
