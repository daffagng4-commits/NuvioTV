package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.TranslateKeyConfigServer
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.player.subtranslate.MlKitModelState
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateSettings
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Auto-Translate settings rows (Gemini Flash + ML Kit offline) kept outside PlayerSettingsDataStore. */
@Composable
internal fun subtitleTranslateSettingsItems(enabled: Boolean) {
    val context = LocalContext.current
    SubtitleTranslateSettings.ensureLoaded(context)
    val autoTranslateOn by SubtitleTranslateSettings.autoTranslateEnabled.collectAsStateWithLifecycle()
    val hasGeminiKey by SubtitleTranslateSettings.hasGeminiApiKey.collectAsStateWithLifecycle()
    val mlKitState by SubtitleTranslateSettings.mlKitModelStatus.collectAsStateWithLifecycle()
    var showQrDialog by remember { mutableStateOf(false) }

    val modelStatusText = when (mlKitState) {
        MlKitModelState.NotDownloaded -> stringResource(R.string.sub_translate_model_not_downloaded)
        MlKitModelState.Downloading -> stringResource(R.string.sub_translate_model_downloading)
        MlKitModelState.Ready -> stringResource(R.string.sub_translate_model_ready)
        is MlKitModelState.Error -> stringResource(R.string.sub_translate_model_error)
    }

    SettingsToggleRow(
        title = stringResource(R.string.sub_translate_toggle_title),
        subtitle = stringResource(R.string.sub_translate_toggle_desc),
        checked = autoTranslateOn,
        onToggle = { SubtitleTranslateSettings.setAutoTranslateEnabled(context, !autoTranslateOn) },
        enabled = enabled,
    )

    SettingsActionRow(
        title = stringResource(R.string.sub_translate_engine_title),
        subtitle = modelStatusText,
        value = SubtitleTranslateSettings.activeEngineModeLabel(hasGeminiKey),
        enabled = enabled,
        onClick = { showQrDialog = true },
    )

    if (showQrDialog) {
        TranslateKeyQrDialog(
            hasGeminiKey = hasGeminiKey,
            onDismiss = { showQrDialog = false },
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TranslateKeyQrDialog(
    hasGeminiKey: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var serverUrl by remember { mutableStateOf<String?>(null) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var manualMode by remember { mutableStateOf(false) }
    var manualKey by remember { mutableStateOf("") }
    var manualFeedback by remember { mutableStateOf<String?>(null) }
    var manualFeedbackError by remember { mutableStateOf(false) }
    val strSaved = stringResource(R.string.manual_input_saved)
    val strInvalidKey = stringResource(R.string.manual_input_invalid_key)
    val closeFocus = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        val serverLock = Any()
        var disposed = false
        var activeServer: TranslateKeyConfigServer? = null
        val startJob = coroutineScope.launch(Dispatchers.IO) {
            val ip = DeviceIpAddress.get(context)
            if (ip.isNullOrBlank()) {
                withContext(Dispatchers.Main.immediate) {
                    if (!disposed) {
                        errorMessage = "Wi-Fi / LAN tidak terhubung. Sambungkan TV dan HP ke jaringan yang sama lalu coba lagi."
                    }
                }
                return@launch
            }
            val started = TranslateKeyConfigServer.startOnAvailablePort(
                isKeyConfiguredProvider = { SubtitleTranslateSettings.hasGeminiApiKey.value },
                onKeySaved = { key -> SubtitleTranslateSettings.setGeminiApiKey(context, key) },
                onKeyCleared = { SubtitleTranslateSettings.clearGeminiApiKey(context) },
            )
            if (started == null) {
                withContext(Dispatchers.Main.immediate) {
                    if (!disposed) {
                        errorMessage = "Tidak ada port lokal yang tersedia."
                    }
                }
                return@launch
            }
            val accepted = synchronized(serverLock) {
                if (disposed) {
                    false
                } else {
                    activeServer = started
                    true
                }
            }
            if (!accepted) {
                runCatching { started.stop() }
                return@launch
            }
            val url = "http://$ip:${started.listeningPort}"
            val generatedBitmap = runCatching { QrCodeGenerator.generate(url, 420, margin = 2) }.getOrNull()
            withContext(Dispatchers.Main.immediate) {
                if (!disposed) {
                    serverUrl = url
                    qrBitmap = generatedBitmap
                }
            }
        }
        onDispose {
            val toStop = synchronized(serverLock) {
                disposed = true
                val current = activeServer
                activeServer = null
                current
            }
            startJob.cancel()
            if (toStop != null) {
                coroutineScope.launch(Dispatchers.IO) {
                    runCatching { toStop.stop() }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        delay(80)
        runCatching { closeFocus.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.sub_translate_qr_title),
        subtitle = SubtitleTranslateSettings.activeEngineModeLabel(hasGeminiKey),
        width = 500.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                manualMode -> {
                    OutlinedTextField(
                        value = manualKey,
                        onValueChange = { manualKey = it },
                        label = { Text(stringResource(R.string.manual_input_gemini_key_label)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.28f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            cursorColor = Color.White,
                            focusedLabelColor = Color.White,
                            unfocusedLabelColor = NuvioTheme.colors.TextSecondary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    manualFeedback?.let { msg ->
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (manualFeedbackError) Color(0xFFFECACA) else Color(0xFFBBF7D0),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val cleaned = manualKey.trim()
                                val valid = cleaned.length >= 16 && cleaned.none { it.isWhitespace() || it.isISOControl() }
                                if (valid) {
                                    SubtitleTranslateSettings.setGeminiApiKey(context, cleaned)
                                    manualKey = ""
                                    manualFeedback = strSaved
                                    manualFeedbackError = false
                                } else {
                                    manualFeedback = strInvalidKey
                                    manualFeedbackError = true
                                }
                            },
                            colors = ButtonDefaults.colors(
                                containerColor = NuvioTheme.colors.Secondary,
                                focusedContainerColor = Color.White,
                                contentColor = NuvioTheme.colors.OnSecondary,
                                focusedContentColor = Color.Black,
                            ),
                        ) {
                            Text(text = stringResource(R.string.manual_input_save))
                        }
                        if (hasGeminiKey) {
                            Button(
                                onClick = {
                                    SubtitleTranslateSettings.clearGeminiApiKey(context)
                                    manualFeedback = null
                                },
                                colors = ButtonDefaults.colors(
                                    containerColor = Color(0xFFB91C1C),
                                    focusedContainerColor = Color.White,
                                    contentColor = Color.White,
                                    focusedContentColor = Color.Black,
                                ),
                            ) {
                                Text(text = stringResource(R.string.manual_input_clear))
                            }
                        }
                    }
                }
                !errorMessage.isNullOrBlank() -> {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFFFB37A),
                    textAlign = TextAlign.Center,
                )
            } else -> {
                qrBitmap?.let { bitmap ->
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.sub_translate_qr_cd),
                        modifier = Modifier
                            .size(200.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(6.dp),
                    )
                }
                serverUrl?.let { url ->
                    Text(
                        text = url,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = NuvioTheme.colors.TextPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    text = stringResource(R.string.sub_translate_qr_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        manualMode = !manualMode
                        manualFeedback = null
                    },
                    colors = ButtonDefaults.colors(
                        containerColor = NuvioTheme.colors.BackgroundCard,
                        focusedContainerColor = Color.White,
                        contentColor = NuvioTheme.colors.TextPrimary,
                        focusedContentColor = Color.Black,
                    ),
                ) {
                    Text(
                        text = stringResource(
                            if (manualMode) R.string.manual_input_back_to_qr else R.string.manual_input_toggle_on_tv,
                        ),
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
                    Text(text = stringResource(R.string.sub_translate_qr_close))
                }
            }
        }
    }
}
