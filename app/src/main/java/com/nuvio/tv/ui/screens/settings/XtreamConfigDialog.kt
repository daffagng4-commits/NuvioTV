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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.iptv.XtreamStreamFormat
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

@Composable
fun XtreamConfigDialog(
    uiState: XtreamConfigUiState,
    onSelectFormat: (XtreamStreamFormat) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
    onSaveManualCredentials: (String, String, String, XtreamStreamFormat) -> Unit = { _, _, _, _ -> },
) {
    val closeFocus = remember { FocusRequester() }
    var manualMode by remember { mutableStateOf(false) }
    var manualUrl by remember { mutableStateOf("") }
    var manualUser by remember { mutableStateOf("") }
    var manualPass by remember { mutableStateOf("") }
    var manualFormat by remember(uiState.preferredFormat) { mutableStateOf(uiState.preferredFormat) }

    LaunchedEffect(uiState.isDialogOpen, uiState.serverUrl) {
        delay(80)
        runCatching { closeFocus.requestFocus() }
    }

    val scrollState = rememberScrollState()
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Color.White,
        unfocusedBorderColor = Color.White.copy(alpha = 0.28f),
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        cursorColor = Color.White,
        focusedLabelColor = Color.White,
        unfocusedLabelColor = NuvioTheme.colors.TextSecondary,
    )

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.iptv_lite_title),
        subtitle = stringResource(R.string.iptv_lite_dialog_subtitle),
        width = 680.dp,
    ) {
        if (manualMode) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = manualUrl,
                    onValueChange = { manualUrl = it },
                    label = { Text(stringResource(R.string.manual_input_xtream_url_label)) },
                    placeholder = { Text("http://provider.example:8080") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = manualUser,
                    onValueChange = { manualUser = it },
                    label = { Text(stringResource(R.string.manual_input_xtream_user_label)) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = manualPass,
                    onValueChange = { manualPass = it },
                    label = { Text(stringResource(R.string.manual_input_xtream_pass_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(XtreamStreamFormat.MPEG_TS, XtreamStreamFormat.HLS_M3U8).forEach { format ->
                        val selected = manualFormat == format
                        Button(
                            onClick = { manualFormat = format },
                            colors = ButtonDefaults.colors(
                                containerColor = if (selected) MaterialTheme.colorScheme.primary else NuvioTheme.colors.BackgroundCard,
                                focusedContainerColor = Color.White,
                                contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else NuvioTheme.colors.TextPrimary,
                                focusedContentColor = Color.Black,
                            ),
                        ) {
                            Text(text = format.label, maxLines = 1)
                        }
                    }
                }
                uiState.statusMessage?.let { msg ->
                    Text(text = msg, style = MaterialTheme.typography.bodySmall, color = Color(0xFFBBF7D0))
                }
                uiState.errorMessage?.let { err ->
                    Text(text = err, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFECACA))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                ) {
                    Button(
                        onClick = { manualMode = false },
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = Color.White,
                            contentColor = NuvioTheme.colors.TextPrimary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(text = stringResource(R.string.manual_input_back_to_qr), maxLines = 1)
                    }
                    Button(
                        onClick = {
                            onSaveManualCredentials(manualUrl, manualUser, manualPass, manualFormat)
                        },
                        enabled = !uiState.isVerifyingManual,
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.Secondary,
                            focusedContainerColor = Color.White,
                            contentColor = NuvioTheme.colors.OnSecondary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(
                            text = stringResource(R.string.manual_input_save),
                            maxLines = 1,
                        )
                    }
                }
            }
            return@NuvioDialog
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left column: crisp QR code + compact LAN URL
            Column(
                modifier = Modifier.width(200.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                uiState.qrBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.iptv_lite_qr_cd),
                        modifier = Modifier
                            .size(164.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(8.dp),
                    )
                }

                uiState.serverUrl?.let { url ->
                    Text(
                        text = url.substringBefore("?"),
                        style = MaterialTheme.typography.labelSmall,
                        color = NuvioTheme.colors.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Right column: status, confirmation/error messages, format toggle, actions
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val connectionSummary = if (uiState.isConfigured && !uiState.connectedHost.isNullOrBlank()) {
                    val info = uiState.accountInfo
                    val extra = buildList {
                        info?.status?.takeIf { it.isNotBlank() }?.let(::add)
                        if (info?.activeCons != null && info.maxConnections != null) {
                            add("${info.activeCons}/${info.maxConnections}")
                        }
                    }.joinToString(" · ")
                    if (extra.isNotBlank()) {
                        stringResource(R.string.iptv_lite_connected_with_info, uiState.connectedHost, extra)
                    } else {
                        stringResource(R.string.iptv_lite_connected_host, uiState.connectedHost)
                    }
                } else {
                    stringResource(R.string.iptv_lite_not_configured)
                }

                Text(
                    text = connectionSummary,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (uiState.isConfigured) Color(0xFF86EFAC) else NuvioTheme.colors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                uiState.statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFBBF7D0),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                uiState.errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFECACA),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (uiState.isConfigured) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(XtreamStreamFormat.MPEG_TS, XtreamStreamFormat.HLS_M3U8).forEach { format ->
                            val selected = uiState.preferredFormat == format
                            Button(
                                onClick = { onSelectFormat(format) },
                                colors = ButtonDefaults.colors(
                                    containerColor = if (selected) MaterialTheme.colorScheme.primary else NuvioTheme.colors.BackgroundCard,
                                    focusedContainerColor = Color.White,
                                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else NuvioTheme.colors.TextPrimary,
                                    focusedContentColor = Color.Black,
                                ),
                            ) {
                                Text(text = format.label, maxLines = 1)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    Button(
                        onClick = { manualMode = true },
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            focusedContainerColor = Color.White,
                            contentColor = NuvioTheme.colors.TextPrimary,
                            focusedContentColor = Color.Black,
                        ),
                    ) {
                        Text(text = stringResource(R.string.manual_input_toggle_on_tv), maxLines = 1)
                    }
                    if (uiState.isConfigured) {
                        Button(
                            onClick = onDisconnect,
                            colors = ButtonDefaults.colors(
                                containerColor = Color(0xFFB91C1C),
                                focusedContainerColor = Color.White,
                                contentColor = Color.White,
                                focusedContentColor = Color.Black,
                            ),
                        ) {
                            Text(text = stringResource(R.string.iptv_lite_btn_disconnect), maxLines = 1)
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
