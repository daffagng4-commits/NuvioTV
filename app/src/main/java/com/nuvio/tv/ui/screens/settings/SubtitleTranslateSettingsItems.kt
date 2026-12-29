package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.delay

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
    val closeFocus = remember { FocusRequester() }

    DisposableEffect(Unit) {
        val ip = DeviceIpAddress.get(context)
        var activeServer: TranslateKeyConfigServer? = null
        if (ip.isNullOrBlank()) {
            errorMessage = "Wi-Fi / LAN tidak terhubung. Sambungkan TV dan HP ke jaringan yang sama lalu coba lagi."
        } else {
            activeServer = TranslateKeyConfigServer.startOnAvailablePort(
                isKeyConfiguredProvider = { SubtitleTranslateSettings.hasGeminiApiKey.value },
                onKeySaved = { key -> SubtitleTranslateSettings.setGeminiApiKey(context, key) },
                onKeyCleared = { SubtitleTranslateSettings.clearGeminiApiKey(context) },
            )
            if (activeServer == null) {
                errorMessage = "Tidak ada port lokal yang tersedia."
            } else {
                val url = "http://$ip:${activeServer.listeningPort}"
                serverUrl = url
                qrBitmap = runCatching { QrCodeGenerator.generate(url, 420, margin = 2) }.getOrNull()
            }
        }
        onDispose {
            runCatching { activeServer?.stop() }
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
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFFFB37A),
                    textAlign = TextAlign.Center,
                )
            } else {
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
