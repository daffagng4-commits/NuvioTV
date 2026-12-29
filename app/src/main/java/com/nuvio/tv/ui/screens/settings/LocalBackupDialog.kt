@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

@Composable
fun LocalBackupDialog(
    uiState: LocalBackupUiState,
    onConfirmRestore: () -> Unit,
    onRejectRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val pending = uiState.pendingRestore
    if (pending != null) {
        val confirmFocus = remember { FocusRequester() }
        LaunchedEffect(pending.id) {
            delay(80)
            runCatching { confirmFocus.requestFocus() }
        }
        val sections = buildList {
            if (pending.summary.hasAddonsSection) add("Addons (${pending.summary.addonCount} URL)")
            if (pending.summary.hasPlayerSection) add("Player & Subtitle")
            if (pending.summary.hasLayoutThemeSection) add("Layout & Tema")
        }
        NuvioDialog(
            onDismiss = onRejectRestore,
            title = stringResource(R.string.local_backup_confirm_title),
            subtitle = stringResource(R.string.local_backup_confirm_subtitle),
            width = 520.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Bagian yang akan diterapkan:\n• ${sections.joinToString("\n• ")}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextPrimary,
                )
                if (pending.summary.exportedAtUtc.isNotBlank()) {
                    Text(
                        text = "Tanggal backup: ${pending.summary.exportedAtUtc}",
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                ) {
                    Button(
                        onClick = onRejectRestore,
                        enabled = !uiState.isApplying,
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = Color.White,
                            contentColor = NuvioTheme.colors.TextPrimary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(text = stringResource(R.string.local_backup_btn_cancel))
                    }
                    Button(
                        onClick = onConfirmRestore,
                        enabled = !uiState.isApplying,
                        modifier = Modifier.focusRequester(confirmFocus),
                        colors = ButtonDefaults.colors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            focusedContainerColor = Color.White,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(text = stringResource(R.string.local_backup_btn_apply))
                    }
                }
            }
        }
        return
    }

    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(uiState.isDialogOpen, uiState.serverUrl) {
        delay(80)
        runCatching { closeFocus.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.local_backup_title),
        subtitle = stringResource(R.string.local_backup_dialog_subtitle),
        width = 520.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!uiState.errorMessage.isNullOrBlank()) {
                Text(
                    text = uiState.errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFFFB37A),
                    textAlign = TextAlign.Center,
                )
            } else {
                uiState.qrBitmap?.let { bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.local_backup_qr_cd),
                        modifier = Modifier
                            .size(200.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(6.dp),
                    )
                }
                uiState.serverUrl?.let { url ->
                    Text(
                        text = url,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = NuvioTheme.colors.TextPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    text = stringResource(R.string.local_backup_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }

            if (!uiState.statusMessage.isNullOrBlank()) {
                Text(
                    text = uiState.statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF9BE2AF),
                    textAlign = TextAlign.Center,
                )
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier.focusRequester(closeFocus),
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    focusedContainerColor = Color.White,
                    contentColor = NuvioTheme.colors.TextPrimary,
                    focusedContentColor = Color.Black,
                ),
            ) {
                Text(text = stringResource(R.string.local_backup_btn_close))
            }
        }
    }
}
