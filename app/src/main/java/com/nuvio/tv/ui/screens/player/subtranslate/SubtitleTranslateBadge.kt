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

    val (label, backgroundColor) = when (state) {
        SubtitleTranslateState.Idle -> return
        SubtitleTranslateState.DownloadingModel ->
            stringResource(R.string.sub_translate_badge_downloading) to Color(0xFFB45309)
        is SubtitleTranslateState.Translating -> when (state.engine) {
            TranslateEngineKind.GEMINI ->
                stringResource(R.string.sub_translate_badge_gemini_progress, state.progressPct) to Color(0xFF1D4ED8)
            TranslateEngineKind.ML_KIT ->
                stringResource(R.string.sub_translate_badge_mlkit_progress, state.progressPct) to Color(0xFF1D4ED8)
        }
        is SubtitleTranslateState.Active -> when (state.engine) {
            TranslateEngineKind.GEMINI ->
                stringResource(R.string.sub_translate_badge_gemini_active) to Color(0xFF15803D)
            TranslateEngineKind.ML_KIT ->
                stringResource(R.string.sub_translate_badge_mlkit_active) to Color(0xFF15803D)
        }
        is SubtitleTranslateState.ActiveLive -> when (state.engine) {
            TranslateEngineKind.GEMINI -> if (state.translatedLines <= 0) {
                stringResource(R.string.sub_translate_badge_preparing_gemini) to Color(0xFF1D4ED8)
            } else {
                stringResource(R.string.sub_translate_badge_gemini_live, state.translatedLines) to Color(0xFF15803D)
            }
            TranslateEngineKind.ML_KIT -> if (state.translatedLines <= 0) {
                stringResource(R.string.sub_translate_badge_preparing_mlkit) to Color(0xFF1D4ED8)
            } else {
                stringResource(R.string.sub_translate_badge_mlkit_live, state.translatedLines) to Color(0xFF15803D)
            }
        }
        is SubtitleTranslateState.FallbackToMlKit ->
            stringResource(R.string.sub_translate_badge_mlkit_active) to Color(0xFFB45309)
        is SubtitleTranslateState.Unavailable ->
            state.reason.take(28) to Color(0xFFB91C1C)
    }
    val contentColor = Color.White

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
