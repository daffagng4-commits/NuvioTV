package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import com.nuvio.tv.core.iptv.XtreamAccountInfo
import com.nuvio.tv.core.iptv.XtreamAccountStore
import com.nuvio.tv.core.iptv.XtreamRepository
import com.nuvio.tv.core.iptv.XtreamStreamFormat
import com.nuvio.tv.core.iptv.XtreamUrlBuilder
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.XtreamConfigServer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking

data class XtreamConfigUiState(
    val isDialogOpen: Boolean = false,
    val isConfigured: Boolean = false,
    val connectedHost: String? = null,
    val preferredFormat: XtreamStreamFormat = XtreamStreamFormat.HLS_M3U8,
    val accountInfo: XtreamAccountInfo? = null,
    val serverUrl: String? = null,
    val qrBitmap: Bitmap? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

@HiltViewModel
class XtreamConfigViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountStore: XtreamAccountStore,
    private val xtreamRepository: XtreamRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(snapshotFromStore(isDialogOpen = false))
    val uiState: StateFlow<XtreamConfigUiState> = _uiState.asStateFlow()

    private var server: XtreamConfigServer? = null

    fun openDialog() {
        stopServer()
        val ip = DeviceIpAddress.get(context)
        val base = snapshotFromStore(isDialogOpen = true)
        if (ip.isNullOrBlank()) {
            _uiState.value = base.copy(
                errorMessage = "Wi-Fi / LAN tidak terhubung. Sambungkan TV dan HP ke jaringan yang sama.",
            )
            return
        }
        val started = XtreamConfigServer.startOnAvailablePort(
            statusProvider = {
                val creds = accountStore.currentCredentials()
                XtreamConfigServer.XtreamStatusSnapshot(
                    configured = creds != null,
                    host = creds?.let { XtreamUrlBuilder.extractHost(it.serverUrl) },
                    preferredFormat = creds?.preferredFormat ?: XtreamStreamFormat.HLS_M3U8,
                    accountInfo = accountStore.accountInfoFlow.value,
                )
            },
            verifyAccount = { credentials ->
                runBlocking { xtreamRepository.verifyAccount(credentials) }
            },
            onAccountSaved = { credentials, info ->
                accountStore.save(credentials, info)
                xtreamRepository.clearCaches()
                _uiState.update { current ->
                    snapshotFromStore(isDialogOpen = current.isDialogOpen).copy(
                        serverUrl = current.serverUrl,
                        qrBitmap = current.qrBitmap,
                        statusMessage = "Akun terhubung (${info.status}). Tab Live TV aktif di sidebar.",
                        errorMessage = null,
                    )
                }
            },
            onAccountCleared = {
                accountStore.clear()
                xtreamRepository.clearCaches()
                _uiState.update { current ->
                    snapshotFromStore(isDialogOpen = current.isDialogOpen).copy(
                        serverUrl = current.serverUrl,
                        qrBitmap = current.qrBitmap,
                        statusMessage = "Akun IPTV Lite dihapus dari TV.",
                        errorMessage = null,
                    )
                }
            },
        )
        if (started == null) {
            _uiState.value = base.copy(
                errorMessage = "Tidak ada port lokal yang tersedia untuk memulai server QR IPTV Lite.",
            )
            return
        }
        server = started
        val url = "http://$ip:${started.listeningPort}/?token=${started.sessionToken}"
        val qr = runCatching { QrCodeGenerator.generate(url, 420, margin = 2) }.getOrNull()
        _uiState.value = base.copy(
            serverUrl = url,
            qrBitmap = qr,
            errorMessage = null,
            statusMessage = null,
        )
    }

    fun closeDialog() {
        stopServer()
        _uiState.value = snapshotFromStore(isDialogOpen = false)
    }

    fun setPreferredFormat(format: XtreamStreamFormat) {
        accountStore.updatePreferredFormat(format)
        _uiState.update { it.copy(preferredFormat = format) }
    }

    fun disconnectAccount() {
        accountStore.clear()
        xtreamRepository.clearCaches()
        _uiState.update { current ->
            snapshotFromStore(isDialogOpen = current.isDialogOpen).copy(
                serverUrl = current.serverUrl,
                qrBitmap = current.qrBitmap,
                statusMessage = "Akun IPTV Lite diputuskan.",
                errorMessage = null,
            )
        }
    }

    private fun snapshotFromStore(isDialogOpen: Boolean): XtreamConfigUiState {
        val creds = accountStore.currentCredentials()
        return XtreamConfigUiState(
            isDialogOpen = isDialogOpen,
            isConfigured = creds != null,
            connectedHost = creds?.let { XtreamUrlBuilder.extractHost(it.serverUrl) },
            preferredFormat = creds?.preferredFormat ?: XtreamStreamFormat.HLS_M3U8,
            accountInfo = accountStore.accountInfoFlow.value,
        )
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
