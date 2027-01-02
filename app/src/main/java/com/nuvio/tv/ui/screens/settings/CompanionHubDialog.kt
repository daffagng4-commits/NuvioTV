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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
fun CompanionHubDialog(
    uiState: CompanionHubUiState,
    onToggleEnabled: () -> Unit,
    onRegeneratePin: () -> Unit,
    onRevokeAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val runtime = uiState.runtime
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(uiState.isDialogOpen) {
        delay(80)
        runCatching { closeFocus.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.companion_hub_title),
        subtitle = stringResource(R.string.companion_hub_dialog_subtitle),
        width = 680.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left column: 1x Pairing QR + fixed URL + bold 4-digit PIN
            Column(
                modifier = Modifier.width(210.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                uiState.qrBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.companion_hub_qr_cd),
                        modifier = Modifier
                            .size(164.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(8.dp),
                    )
                }

                runtime.baseUrl?.let { url ->
                    Text(
                        text = url,
                        style = MaterialTheme.typography.labelSmall,
                        color = NuvioTheme.colors.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(NuvioTheme.colors.BackgroundCard)
                        .padding(vertical = 8.dp, horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.companion_hub_pin_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = NuvioTheme.colors.TextSecondary,
                    )
                    Text(
                        text = runtime.pin.ifBlank { "----" }.toCharArray().joinToString(" "),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                        ),
                        color = Color.White,
                    )
                }
            }

            // Right column: status, paired phone count, tip, and controls
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val statusText = if (runtime.isRunning) {
                    stringResource(R.string.companion_hub_status_active, runtime.port)
                } else if (!runtime.isEnabled) {
                    stringResource(R.string.companion_hub_status_off)
                } else {
                    runtime.errorMessage ?: stringResource(R.string.companion_hub_status_off)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (runtime.isRunning) Color(0xFF86EFAC) else NuvioTheme.colors.TextSecondary,
                )

                Text(
                    text = stringResource(R.string.companion_hub_paired_count, runtime.pairedDeviceCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextPrimary,
                )

                Text(
                    text = stringResource(R.string.companion_hub_tip),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onToggleEnabled,
                        colors = ButtonDefaults.colors(
                            containerColor = if (runtime.isEnabled) MaterialTheme.colorScheme.primary else NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = Color.White,
                            contentColor = if (runtime.isEnabled) MaterialTheme.colorScheme.onPrimary else NuvioTheme.colors.TextPrimary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(
                            text = if (runtime.isEnabled) {
                                stringResource(R.string.companion_hub_btn_disable)
                            } else {
                                stringResource(R.string.companion_hub_btn_enable)
                            },
                            maxLines = 1,
                        )
                    }
                    Button(
                        onClick = onRegeneratePin,
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = Color.White,
                            contentColor = NuvioTheme.colors.TextPrimary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(text = stringResource(R.string.companion_hub_btn_new_pin), maxLines = 1)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                ) {
                    if (runtime.pairedDeviceCount > 0) {
                        Button(
                            onClick = onRevokeAll,
                            colors = ButtonDefaults.colors(
                                containerColor = Color(0xFFB91C1C),
                                focusedContainerColor = Color.White,
                                contentColor = Color.White,
                                focusedContentColor = Color.Black,
                            ),
                        ) {
                            Text(text = stringResource(R.string.companion_hub_btn_revoke_all), maxLines = 1)
                        }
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
                        Text(text = stringResource(R.string.iptv_lite_btn_close), maxLines = 1)
                    }
                }
            }
        }
    }
}
