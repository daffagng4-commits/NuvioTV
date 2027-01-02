package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.LocalBackupConfigServer
import com.nuvio.tv.core.server.LocalBackupEngine
import com.nuvio.tv.core.server.PendingRestoreRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LocalBackupUiState(
    val isDialogOpen: Boolean = false,
    val serverUrl: String? = null,
    val qrBitmap: Bitmap? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val pendingRestore: PendingRestoreRequest? = null,
    val isApplying: Boolean = false,
)

@HiltViewModel
class LocalBackupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localBackupEngine: LocalBackupEngine,
) : ViewModel() {
    private val _uiState = MutableStateFlow(LocalBackupUiState())
    val uiState: StateFlow<LocalBackupUiState> = _uiState.asStateFlow()

    private var server: LocalBackupConfigServer? = null

    fun openBackupDialog() {
        stopServer()
        val ip = DeviceIpAddress.get(context)
        if (ip.isNullOrBlank()) {
            _uiState.value = LocalBackupUiState(
                isDialogOpen = true,
                errorMessage = "Wi-Fi / LAN tidak terhubung. Sambungkan TV dan HP ke jaringan yang sama lalu coba lagi.",
            )
            return
        }
        val startedServer = LocalBackupConfigServer.startOnAvailablePort(
            backupJsonProvider = localBackupEngine::exportCurrentBackupJson,
            onRestorePending = { request ->
                _uiState.update { current ->
                    current.copy(
                        pendingRestore = request,
                        errorMessage = null,
                        statusMessage = null,
                    )
                }
            },
        )
        if (startedServer == null) {
            _uiState.value = LocalBackupUiState(
                isDialogOpen = true,
                errorMessage = "Tidak ada port lokal yang tersedia untuk memulai server backup.",
            )
            return
        }
        server = startedServer
        val url = "http://$ip:${startedServer.listeningPort}"
        val qr = runCatching { QrCodeGenerator.generate(url, 420, margin = 2) }.getOrNull()
        _uiState.value = LocalBackupUiState(
            isDialogOpen = true,
            serverUrl = url,
            qrBitmap = qr,
            errorMessage = null,
            statusMessage = null,
        )
    }

    fun closeDialog() {
        _uiState.value.pendingRestore?.let { pending ->
            server?.markRestoreRejected(pending.id, "Dialog backup ditutup di TV.")
        }
        stopServer()
        _uiState.value = LocalBackupUiState(isDialogOpen = false)
    }

    fun confirmPendingRestore() {
        val pending = _uiState.value.pendingRestore ?: return
        if (_uiState.value.isApplying) return
        _uiState.update { it.copy(isApplying = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                localBackupEngine.applyBackupPayload(pending.payload)
                server?.markRestoreConfirmed(pending.id, "Pengaturan berhasil dipulihkan di TV.")
                _uiState.update {
                    it.copy(
                        isApplying = false,
                        pendingRestore = null,
                        statusMessage = "Restore berhasil diterapkan (${pending.summary.addonCount} addon).",
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Gagal menerapkan restore di TV."
                server?.markRestoreRejected(pending.id, msg)
                _uiState.update {
                    it.copy(
                        isApplying = false,
                        pendingRestore = null,
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    fun rejectPendingRestore() {
        val pending = _uiState.value.pendingRestore ?: return
        server?.markRestoreRejected(pending.id, "Restore dibatalkan oleh pengguna di TV.")
        _uiState.update {
            it.copy(
                pendingRestore = null,
                statusMessage = "Permintaan restore dibatalkan.",
            )
        }
    }

    private fun stopServer() {
        runCatching { server?.stop() }
        server = null
    }

    override fun onCleared() {
        stopServer()
        super.onCleared()
    }
}
