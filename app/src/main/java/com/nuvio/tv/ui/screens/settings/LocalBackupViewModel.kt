package com.nuvio.tv.ui.screens.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.AddonsBackupSection
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.LayoutThemeBackupSection
import com.nuvio.tv.core.server.LocalBackupConfigServer
import com.nuvio.tv.core.server.LocalBackupPayload
import com.nuvio.tv.core.server.LocalBackupSerializer
import com.nuvio.tv.core.server.PendingRestoreRequest
import com.nuvio.tv.core.server.PlayerBackupSection
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.local.ImagePerformancePreferences
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.ThemeDataStore
import com.nuvio.tv.domain.model.AppFont
import com.nuvio.tv.domain.model.AppTheme
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.SidebarGlass
import com.nuvio.tv.ui.screens.player.audiosync.AudioSamplingMode
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncFallback
import com.nuvio.tv.ui.screens.player.audiosync.AudioSyncSettings
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.subtranslate.SubtitleTranslateSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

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
    private val addonPreferences: AddonPreferences,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val themeDataStore: ThemeDataStore,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val imagePerformancePreferences: ImagePerformancePreferences,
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
            backupJsonProvider = ::exportCurrentBackupJson,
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
                applyBackupPayload(pending.payload)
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

    private fun exportCurrentBackupJson(): String = runBlocking {
        AutoSyncPreferences.ensureLoaded(context)
        AudioSyncFallback.initialize(context)

        val addonUrls = addonPreferences.installedAddonUrls.first()
        val addonStates = addonPreferences.addonEnabledStates.first()
        val player = playerSettingsDataStore.playerSettings.first()
        val sub = player.subtitleStyle
        val themeSelection = themeDataStore.themeSelection.first()
        val selectedFont = themeDataStore.selectedFont.first()
        val amoledMode = themeDataStore.amoledMode.first()
        val homeLayout = layoutPreferenceDataStore.selectedLayout.first()
        val heroEnabled = layoutPreferenceDataStore.heroSectionEnabled.first()
        val sidebarCollapsed = layoutPreferenceDataStore.sidebarCollapsedByDefault.first()
        val modernSidebar = layoutPreferenceDataStore.modernSidebarEnabled.first()
        val modernLandscape = layoutPreferenceDataStore.modernLandscapePostersEnabled.first()
        val continueWatching = layoutPreferenceDataStore.continueWatchingEnabled.first()
        val posterLabels = layoutPreferenceDataStore.posterLabelsEnabled.first()
        val memoryOnlyVerticalScroll = layoutPreferenceDataStore.memoryOnlyVerticalScroll.first()
        val modernSidebarBlurEnabled = layoutPreferenceDataStore.modernSidebarGlass.first() != SidebarGlass.NONE
        SubtitleTranslateSettings.ensureLoaded(context)

        val utcFormatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val payload = LocalBackupPayload(
            schemaVersion = LocalBackupSerializer.CURRENT_SCHEMA_VERSION,
            exportedAtUtc = utcFormatter.format(Date()),
            appVersion = BuildConfig.VERSION_NAME,
            addons = AddonsBackupSection(
                urls = addonUrls,
                enabledStates = addonStates,
            ),
            player = PlayerBackupSection(
                internalPlayerEngine = player.internalPlayerEngine.name,
                useLibass = player.useLibass,
                subtitlePreferredLanguage = sub.preferredLanguage,
                subtitleSecondaryLanguage = sub.secondaryPreferredLanguage,
                subtitleSize = sub.size,
                subtitleVerticalOffset = sub.verticalOffset,
                subtitleBold = sub.bold,
                subtitleTextColor = sub.textColor,
                subtitleBackgroundColor = sub.backgroundColor,
                subtitleOutlineEnabled = sub.outlineEnabled,
                subtitleOutlineColor = sub.outlineColor,
                subtitleOutlineWidth = sub.outlineWidth,
                autoSyncEnabled = AutoSyncPreferences.enabled.value,
                autoSyncAggressiveMode = null,
                autoSyncToleranceMs = AutoSyncPreferences.syncToleranceMs.value,
                audioSyncFallbackEnabled = AudioSyncSettings.fallbackEnabled.value,
                audioSyncSamplingMode = AudioSyncSettings.samplingMode.value.name,
                autoFailoverStreamEnabled = null,
                easyModeEnabled = player.easyModeEnabled,
                subtitleAutoTranslateEnabled = SubtitleTranslateSettings.autoTranslateEnabled.value,
                audioNightMode = player.nightMode.name,
                audioCenterMixLevelDb = player.centerMixLevelDb,
                scheduledNightModeEnabled = player.scheduledNightModeEnabled,
                scheduledNightModeStartHour = player.scheduledNightModeStartHour,
                scheduledNightModeEndHour = player.scheduledNightModeEndHour,
                confirmBackToExitEnabled = player.confirmBackToExitEnabled,
            ),
            layoutAndTheme = LayoutThemeBackupSection(
                homeLayout = homeLayout.name,
                appTheme = themeSelection.theme?.name?.takeIf { it in LocalBackupSerializer.STANDARD_THEME_NAMES },
                appFont = selectedFont.name,
                amoledMode = amoledMode,
                heroSectionEnabled = heroEnabled,
                sidebarCollapsedByDefault = sidebarCollapsed,
                modernSidebarEnabled = modernSidebar,
                modernLandscapePostersEnabled = modernLandscape,
                continueWatchingEnabled = continueWatching,
                posterLabelsEnabled = posterLabels,
                rgb565Enabled = imagePerformancePreferences.rgb565Enabled,
                hardwareBitmapsEnabled = imagePerformancePreferences.hardwareBitmapsEnabled,
                memoryOnlyVerticalScroll = memoryOnlyVerticalScroll,
                modernSidebarBlurEnabled = modernSidebarBlurEnabled,
            ),
        )
        LocalBackupSerializer.encode(payload)
    }

    private suspend fun applyBackupPayload(payload: LocalBackupPayload) {
        payload.addons?.let { addons ->
            addonPreferences.setAddonOrder(addons.urls)
            if (addons.enabledStates.isNotEmpty()) {
                addonPreferences.setAddonEnabledStates(addons.enabledStates)
            }
        }

        payload.player?.let { player ->
            player.internalPlayerEngine?.let { engineName ->
                InternalPlayerEngine.entries.firstOrNull { it.name == engineName }?.let {
                    playerSettingsDataStore.setInternalPlayerEngine(it)
                }
            }
            player.useLibass?.let { playerSettingsDataStore.setUseLibass(it) }
            player.subtitlePreferredLanguage?.let { playerSettingsDataStore.setSubtitlePreferredLanguage(it) }
            if (player.subtitleSecondaryLanguage != null) {
                playerSettingsDataStore.setSubtitleSecondaryLanguage(player.subtitleSecondaryLanguage)
            }
            player.subtitleSize?.let { playerSettingsDataStore.setSubtitleSize(it) }
            player.subtitleVerticalOffset?.let { playerSettingsDataStore.setSubtitleVerticalOffset(it) }
            player.subtitleBold?.let { playerSettingsDataStore.setSubtitleBold(it) }
            player.subtitleTextColor?.let { playerSettingsDataStore.setSubtitleTextColor(it) }
            player.subtitleBackgroundColor?.let { playerSettingsDataStore.setSubtitleBackgroundColor(it) }
            player.subtitleOutlineEnabled?.let { playerSettingsDataStore.setSubtitleOutlineEnabled(it) }
            player.subtitleOutlineColor?.let { playerSettingsDataStore.setSubtitleOutlineColor(it) }
            player.subtitleOutlineWidth?.let { playerSettingsDataStore.setSubtitleOutlineWidth(it) }

            AutoSyncPreferences.ensureLoaded(context)
            player.autoSyncEnabled?.let { AutoSyncPreferences.setEnabled(context, it) }
            player.autoSyncToleranceMs?.let { AutoSyncPreferences.setSyncToleranceMs(context, it) }

            AudioSyncFallback.initialize(context)
            player.audioSyncFallbackEnabled?.let { AudioSyncSettings.setFallbackEnabled(it) }
            player.audioSyncSamplingMode?.let { modeName ->
                AudioSamplingMode.entries.firstOrNull { it.name == modeName }?.let {
                    AudioSyncSettings.setSamplingMode(it)
                }
            }
            player.easyModeEnabled?.let {
                playerSettingsDataStore.setEasyModeEnabled(it)
            }
            player.subtitleAutoTranslateEnabled?.let {
                SubtitleTranslateSettings.setAutoTranslateEnabled(context, it)
            }
            player.audioNightMode?.let { modeName ->
                NightMode.entries.firstOrNull { it.name == modeName }?.let {
                    playerSettingsDataStore.setNightMode(it)
                }
            }
            player.audioCenterMixLevelDb?.let {
                playerSettingsDataStore.setCenterMixLevelDb(it)
            }
            player.scheduledNightModeEnabled?.let {
                playerSettingsDataStore.setScheduledNightModeEnabled(it)
            }
            player.scheduledNightModeStartHour?.let {
                playerSettingsDataStore.setScheduledNightModeStartHour(it)
            }
            player.scheduledNightModeEndHour?.let {
                playerSettingsDataStore.setScheduledNightModeEndHour(it)
            }
            player.confirmBackToExitEnabled?.let {
                playerSettingsDataStore.setConfirmBackToExitEnabled(it)
            }
        }

        payload.layoutAndTheme?.let { layout ->
            layout.homeLayout?.let { name ->
                HomeLayout.entries.firstOrNull { it.name == name }?.let {
                    layoutPreferenceDataStore.setLayout(it)
                }
            }
            layout.appTheme?.let { name ->
                if (name in LocalBackupSerializer.STANDARD_THEME_NAMES) {
                    AppTheme.entries.firstOrNull { it.name == name }?.let {
                        themeDataStore.setTheme(it)
                    }
                }
            }
            layout.appFont?.let { name ->
                AppFont.entries.firstOrNull { it.name == name }?.let {
                    themeDataStore.setFont(it)
                }
            }
            layout.amoledMode?.let { themeDataStore.setAmoledMode(it) }
            layout.heroSectionEnabled?.let { layoutPreferenceDataStore.setHeroSectionEnabled(it) }
            layout.sidebarCollapsedByDefault?.let { layoutPreferenceDataStore.setSidebarCollapsedByDefault(it) }
            layout.modernSidebarEnabled?.let { layoutPreferenceDataStore.setModernSidebarEnabled(it) }
            layout.modernLandscapePostersEnabled?.let { layoutPreferenceDataStore.setModernLandscapePostersEnabled(it) }
            layout.continueWatchingEnabled?.let { layoutPreferenceDataStore.setContinueWatchingEnabled(it) }
            layout.posterLabelsEnabled?.let { layoutPreferenceDataStore.setPosterLabelsEnabled(it) }
            layout.rgb565Enabled?.let { imagePerformancePreferences.setRgb565Enabled(it) }
            layout.hardwareBitmapsEnabled?.let { imagePerformancePreferences.setHardwareBitmapsEnabled(it) }
            layout.memoryOnlyVerticalScroll?.let { layoutPreferenceDataStore.setMemoryOnlyVerticalScroll(it) }
            layout.modernSidebarBlurEnabled?.let { blurEnabled ->
                layoutPreferenceDataStore.setModernSidebarGlass(
                    if (blurEnabled) SidebarGlass.DARK else SidebarGlass.NONE,
                )
            }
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
