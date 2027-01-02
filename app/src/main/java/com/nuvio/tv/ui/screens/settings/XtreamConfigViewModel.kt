package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.iptv.XtreamAccountInfo
import com.nuvio.tv.core.iptv.XtreamAccountStore
import com.nuvio.tv.core.iptv.XtreamCredentials
import com.nuvio.tv.core.iptv.XtreamRepository
import com.nuvio.tv.core.iptv.XtreamStreamFormat
import com.nuvio.tv.core.iptv.XtreamUrlBuilder
import com.nuvio.tv.core.iptv.XtreamVerifyResult
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.XtreamConfigServer
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

data class XtreamConfigUiState(
    val isDialogOpen: Boolean = false,
    val isConfigured: Boolean = false,
    val connectedHost: String? = null,
    val preferredFormat: XtreamStreamFormat = XtreamStreamFormat.MPEG_TS,
    val accountInfo: XtreamAccountInfo? = null,
    val serverUrl: String? = null,
    val qrBitmap: Bitmap? = null,
    val isVerifyingManual: Boolean = false,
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

    private val serverLock = Any()
    private val openGeneration = AtomicLong(0L)
    private var openJob: Job? = null
    private var server: XtreamConfigServer? = null

    fun openDialog() {
        val gen = openGeneration.incrementAndGet()
        openJob?.cancel()
        val base = snapshotFromStore(isDialogOpen = true)
        _uiState.value = base
        openJob = viewModelScope.launch(Dispatchers.IO) {
            stopServer()
            if (openGeneration.get() != gen || !isActive) return@launch
            val ip = DeviceIpAddress.get(context)
            if (ip.isNullOrBlank()) {
                if (openGeneration.get() == gen && isActive) {
                    _uiState.value = base.copy(
                        errorMessage = "Wi-Fi / LAN tidak terhubung. Sambungkan TV dan HP ke jaringan yang sama.",
                    )
                }
                return@launch
            }
            val started = XtreamConfigServer.startOnAvailablePort(
                statusProvider = {
                    val creds = accountStore.currentCredentials()
                    XtreamConfigServer.XtreamStatusSnapshot(
                        configured = creds != null,
                        host = creds?.let { XtreamUrlBuilder.extractHost(it.serverUrl) },
                        preferredFormat = creds?.preferredFormat ?: XtreamStreamFormat.MPEG_TS,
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
                if (openGeneration.get() == gen && isActive) {
                    _uiState.value = base.copy(
                        errorMessage = "Tidak ada port lokal yang tersedia untuk memulai server QR IPTV Lite.",
                    )
                }
                return@launch
            }
            val accepted = synchronized(serverLock) {
                if (openGeneration.get() != gen || !isActive) {
                    false
                } else {
                    server = started
                    true
                }
            }
            if (!accepted) {
                runCatching { started.stop() }
                return@launch
            }
            val url = "http://$ip:${started.listeningPort}/?token=${started.sessionToken}"
            val qr = runCatching { QrCodeGenerator.generate(url, 420, margin = 2) }.getOrNull()
            if (openGeneration.get() == gen && isActive) {
                _uiState.value = base.copy(
                    serverUrl = url,
                    qrBitmap = qr,
                    errorMessage = null,
                    statusMessage = null,
                )
            }
        }
    }

    fun closeDialog() {
        openGeneration.incrementAndGet()
        openJob?.cancel()
        openJob = null
        _uiState.value = snapshotFromStore(isDialogOpen = false)
        viewModelScope.launch(Dispatchers.IO) { stopServer() }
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

    fun saveManualCredentials(
        serverUrl: String,
        username: String,
        password: String,
        format: XtreamStreamFormat,
    ) {
        val normalizedUrl = XtreamUrlBuilder.normalizeBaseUrl(serverUrl)
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        if (normalizedUrl == null || cleanUser.isEmpty() || cleanPass.isEmpty()) {
            _uiState.update {
                it.copy(
                    errorMessage = "URL server, username, dan password wajib diisi dengan benar.",
                    statusMessage = null,
                )
            }
            return
        }
        val creds = XtreamCredentials(
            serverUrl = normalizedUrl,
            username = cleanUser,
            password = cleanPass,
            preferredFormat = format,
        )
        _uiState.update { it.copy(isVerifyingManual = true, errorMessage = null, statusMessage = null) }
        viewModelScope.launch {
            when (val result = xtreamRepository.verifyAccount(creds)) {
                is XtreamVerifyResult.Success -> {
                    accountStore.save(creds, result.accountInfo)
                    xtreamRepository.clearCaches()
                    _uiState.update { current ->
                        snapshotFromStore(isDialogOpen = current.isDialogOpen).copy(
                            serverUrl = current.serverUrl,
                            qrBitmap = current.qrBitmap,
                            isVerifyingManual = false,
                            statusMessage = "Akun terhubung (${result.accountInfo.status}). Tab Live TV aktif di sidebar.",
                            errorMessage = null,
                        )
                    }
                }
                is XtreamVerifyResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isVerifyingManual = false,
                            errorMessage = XtreamUrlBuilder.redactForLog(result.message),
                            statusMessage = null,
                        )
                    }
                }
            }
        }
    }

    private fun snapshotFromStore(isDialogOpen: Boolean): XtreamConfigUiState {
        val creds = accountStore.currentCredentials()
        return XtreamConfigUiState(
            isDialogOpen = isDialogOpen,
            isConfigured = creds != null,
            connectedHost = creds?.let { XtreamUrlBuilder.extractHost(it.serverUrl) },
            preferredFormat = creds?.preferredFormat ?: XtreamStreamFormat.MPEG_TS,
            accountInfo = accountStore.accountInfoFlow.value,
        )
    }

    private fun stopServer() {
        val toStop = synchronized(serverLock) {
            val current = server
            server = null
            current
        }
        runCatching { toStop?.stop() }
    }

    override fun onCleared() {
        openGeneration.incrementAndGet()
        openJob?.cancel()
        openJob = null
        CoroutineScope(Dispatchers.IO).launch { stopServer() }
        super.onCleared()
    }
}
