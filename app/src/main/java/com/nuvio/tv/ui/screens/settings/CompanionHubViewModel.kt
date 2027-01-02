package com.nuvio.tv.ui.screens.settings

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.CompanionHubManager
import com.nuvio.tv.core.server.CompanionHubRuntimeState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CompanionHubUiState(
    val isDialogOpen: Boolean = false,
    val runtime: CompanionHubRuntimeState = CompanionHubRuntimeState(),
    val qrBitmap: Bitmap? = null,
)

@HiltViewModel
class CompanionHubViewModel @Inject constructor(
    private val hubManager: CompanionHubManager,
) : ViewModel() {
    private val _uiState = MutableStateFlow(CompanionHubUiState(runtime = hubManager.runtimeState.value))
    val uiState: StateFlow<CompanionHubUiState> = _uiState.asStateFlow()

    private var lastQrUrl: String? = null

    init {
        viewModelScope.launch {
            hubManager.runtimeState.collect { runtime ->
                _uiState.update { current ->
                    val qr = if (current.isDialogOpen) {
                        resolveQrBitmap(runtime.pairUrl)
                    } else {
                        null
                    }
                    current.copy(runtime = runtime, qrBitmap = qr)
                }
            }
        }
    }

    fun openDialog() {
        val runtime = hubManager.runtimeState.value
        _uiState.value = CompanionHubUiState(
            isDialogOpen = true,
            runtime = runtime,
            qrBitmap = resolveQrBitmap(runtime.pairUrl),
        )
    }

    fun closeDialog() {
        lastQrUrl = null
        _uiState.update { it.copy(isDialogOpen = false, qrBitmap = null) }
    }

    fun toggleHubEnabled() {
        hubManager.setHubEnabled(!_uiState.value.runtime.isEnabled)
    }

    fun regeneratePin() {
        hubManager.regeneratePin()
    }

    fun revokeAllDevices() {
        hubManager.revokeAllDevices()
    }

    private fun resolveQrBitmap(url: String?): Bitmap? {
        if (url.isNullOrBlank()) {
            lastQrUrl = null
            return null
        }
        val existing = _uiState.value.qrBitmap
        if (url == lastQrUrl && existing != null) return existing
        val generated = runCatching { QrCodeGenerator.generate(url, 420, margin = 2) }.getOrNull()
        lastQrUrl = url
        return generated
    }
}
