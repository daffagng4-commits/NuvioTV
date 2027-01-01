@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.player.AvCalibrationPolicy
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AvSyncCalibrationDialog(
    onLoadDeviceDelay: suspend () -> Pair<String, Int>,
    onSaveDeviceDelay: suspend (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var routeLabel by remember { mutableStateOf("...") }
    var offsetMs by remember { mutableIntStateOf(0) }
    var isFlashing by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    val saveFocusRequester = remember { FocusRequester() }

    val beepPcm = remember { AvCalibrationPolicy.generateSineBeepPcm16() }
    val audioTrack = remember {
        runCatching {
            val minBuf = AudioTrack.getMinBufferSize(
                AvCalibrationPolicy.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(beepPcm.size * 2)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(AvCalibrationPolicy.SAMPLE_RATE_HZ)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf, beepPcm.size * 2))
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
                .apply {
                    write(beepPcm, 0, beepPcm.size)
                }
        }.getOrNull()
    }

    DisposableEffect(audioTrack) {
        onDispose {
            runCatching {
                audioTrack?.stop()
                audioTrack?.release()
            }
        }
    }

    LaunchedEffect(Unit) {
        val loaded = runCatching { onLoadDeviceDelay() }.getOrNull()
        if (loaded != null) {
            routeLabel = loaded.first
            offsetMs = AvCalibrationPolicy.clampOffsetMs(loaded.second)
        }
        runCatching { saveFocusRequester.requestFocus() }
    }

    LaunchedEffect(audioTrack) {
        while (isActive) {
            val currentOffset = AvCalibrationPolicy.clampOffsetMs(offsetMs)
            val triggerFlash: suspend () -> Unit = {
                isFlashing = true
                delay(AvCalibrationPolicy.FLASH_DURATION_MS)
                isFlashing = false
            }
            val triggerBeep: suspend () -> Unit = {
                withContext(Dispatchers.Default) {
                    runCatching {
                        audioTrack?.let { track ->
                            track.pause()
                            track.flush()
                            track.reloadStaticData()
                            track.play()
                        }
                    }
                }
            }
            val delayAbs = kotlin.math.abs(currentOffset).toLong()
            if (currentOffset >= 0) {
                launch { triggerFlash() }
                if (delayAbs > 0L) delay(delayAbs)
                triggerBeep()
            } else {
                triggerBeep()
                delay(delayAbs)
                triggerFlash()
            }
            val remaining = (AvCalibrationPolicy.PULSE_PERIOD_MS - delayAbs - AvCalibrationPolicy.FLASH_DURATION_MS)
                .coerceAtLeast(180L)
            delay(remaining)
        }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.audio_av_calibration_title),
        subtitle = stringResource(R.string.audio_av_calibration_subtitle, routeLabel),
        width = 560.dp,
        suppressFirstKeyUp = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .focusable()
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft -> {
                            offsetMs = AvCalibrationPolicy.stepOffsetMs(offsetMs, -1)
                            true
                        }
                        Key.DirectionRight -> {
                            offsetMs = AvCalibrationPolicy.stepOffsetMs(offsetMs, 1)
                            true
                        }
                        else -> false
                    }
                },
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isFlashing) Color.White else Color(0xFF15181E))
                    .border(2.dp, NuvioTheme.colors.Border, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isFlashing) "FLASH" else AvCalibrationPolicy.formatOffsetMs(offsetMs),
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (isFlashing) Color.Black else NuvioTheme.colors.TextPrimary,
                )
            }

            Text(
                text = stringResource(R.string.audio_av_calibration_hint),
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = { offsetMs = AvCalibrationPolicy.stepOffsetMs(offsetMs, -1) }) {
                    Text("-25 ms")
                }
                Button(onClick = { offsetMs = AvCalibrationPolicy.stepOffsetMs(offsetMs, 1) }) {
                    Text("+25 ms")
                }
                Button(onClick = { offsetMs = 0 }) {
                    Text(stringResource(R.string.audio_av_calibration_reset))
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    modifier = Modifier.focusRequester(saveFocusRequester),
                    enabled = !isSaving,
                    onClick = {
                        isSaving = true
                        scope.launch {
                            runCatching { onSaveDeviceDelay(offsetMs) }
                            isSaving = false
                            onDismiss()
                        }
                    },
                ) {
                    Text(stringResource(R.string.audio_av_calibration_save))
                }
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.local_backup_btn_close))
                }
            }
        }
    }
}
