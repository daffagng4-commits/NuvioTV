@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

@Composable
fun SleepTimerSelectionDialog(
    currentMode: SleepTimerMode,
    isLive: Boolean,
    onSelectMode: (SleepTimerMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val modes = remember(isLive) { PlayerSleepTimerPolicy.availableModes(isLive) }
    val selectedRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { selectedRequester.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.sleep_timer_title),
        subtitle = stringResource(R.string.sleep_timer_subtitle),
        width = 420.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            modes.forEach { mode ->
                val isSelected = mode == currentMode
                var focused by remember { mutableStateOf(false) }
                val bg = when {
                    focused -> Color.White
                    isSelected -> NuvioTheme.colors.Secondary
                    else -> NuvioTheme.colors.BackgroundCard
                }
                val fg = when {
                    focused -> Color.Black
                    isSelected -> NuvioTheme.colors.OnSecondary
                    else -> Color.White
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isSelected) Modifier.focusRequester(selectedRequester) else Modifier)
                        .clip(RoundedCornerShape(10.dp))
                        .background(bg)
                        .onFocusChanged { focused = it.isFocused }
                        .clickable {
                            onSelectMode(mode)
                            onDismiss()
                        }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = sleepTimerModeLabel(mode),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (isSelected || focused) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = fg,
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = fg,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SleepTimerWarningBanner(
    visible: Boolean,
    remainingMs: Long?,
    onExtend15Min: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { -it / 2 },
        exit = fadeOut() + slideOutVertically { -it / 2 },
        modifier = modifier.zIndex(6f),
    ) {
        val countdown = PlayerSleepTimerPolicy.formatRemainingCompact(remainingMs)
            .ifBlank { "0:30" }
        Row(
            modifier = Modifier
                .padding(top = 24.dp, end = 28.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xE6111622))
                .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(14.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Bedtime,
                contentDescription = null,
                tint = Color(0xFFFDE68A),
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.sleep_timer_warning_text, countdown),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
            )
            Button(
                onClick = onExtend15Min,
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.Secondary,
                    focusedContainerColor = Color.White,
                    contentColor = NuvioTheme.colors.OnSecondary,
                    focusedContentColor = Color.Black,
                ),
            ) {
                Text(text = stringResource(R.string.sleep_timer_extend_15m), maxLines = 1)
            }
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.colors(
                    containerColor = Color(0xFF283042),
                    focusedContainerColor = Color.White,
                    contentColor = Color.White,
                    focusedContentColor = Color.Black,
                ),
            ) {
                Text(text = stringResource(R.string.sleep_timer_cancel), maxLines = 1)
            }
        }
    }
}

@Composable
fun SleepTimerBadgePill(
    mode: SleepTimerMode,
    remainingMs: Long?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val label = if (mode == SleepTimerMode.END_OF_EPISODE) {
        stringResource(R.string.sleep_timer_badge_eoe)
    } else {
        PlayerSleepTimerPolicy.formatRemainingCompact(remainingMs).ifBlank {
            stringResource(R.string.sleep_timer_minutes_format, mode.durationMinutes ?: 0)
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (focused) Color.White else Color(0xCC1E293B))
            .border(
                width = 1.dp,
                color = if (focused) Color.White else Color(0x99FDE68A),
                shape = RoundedCornerShape(999.dp),
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Bedtime,
                contentDescription = null,
                tint = if (focused) Color.Black else Color(0xFFFDE68A),
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (focused) Color.Black else Color.White,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun sleepTimerModeLabel(mode: SleepTimerMode): String = when (mode) {
    SleepTimerMode.OFF -> stringResource(R.string.sleep_timer_off)
    SleepTimerMode.MIN_15 -> stringResource(R.string.sleep_timer_minutes_format, 15)
    SleepTimerMode.MIN_30 -> stringResource(R.string.sleep_timer_minutes_format, 30)
    SleepTimerMode.MIN_45 -> stringResource(R.string.sleep_timer_minutes_format, 45)
    SleepTimerMode.MIN_60 -> stringResource(R.string.sleep_timer_minutes_format, 60)
    SleepTimerMode.END_OF_EPISODE -> stringResource(R.string.sleep_timer_end_of_episode)
}
