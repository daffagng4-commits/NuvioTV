package com.nuvio.tv.core.server

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.STREAM_BADGE_IMPORT_LIMIT
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.core.streams.StreamBadgeRulesParser
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request

data class CompanionHubRuntimeState(
    val isEnabled: Boolean = true,
    val isRunning: Boolean = false,
    val ipAddress: String? = null,
    val port: Int = CompanionHubServer.DEFAULT_START_PORT,
    val baseUrl: String? = null,
    val pairUrl: String? = null,
    val pin: String = "",
    val pairedDeviceCount: Int = 0,
    val errorMessage: String? = null,
)

/**
 * Foreground-only lifecycle manager for [CompanionHubServer].
 * Starts in `MainActivity.onStart()` and stops cleanly in `MainActivity.onStop()`.
 */
@Singleton
class CompanionHubManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val authStore: CompanionHubAuthStore,
    private val addonPreferences: AddonPreferences,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val localBackupEngine: LocalBackupEngine,
    okHttpClient: OkHttpClient,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serverLock = Any()
    private val badgeClient = okHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activityForeground: Boolean = false
    private var server: CompanionHubServer? = null

    private val _runtimeState = MutableStateFlow(buildState(isRunning = false, ip = null, port = CompanionHubServer.DEFAULT_START_PORT, error = null))
    val runtimeState: StateFlow<CompanionHubRuntimeState> = _runtimeState.asStateFlow()

    fun onActivityStart() {
        activityForeground = true
        ioScope.launch {
            synchronized(serverLock) {
                if (!activityForeground) return@launch
                if (!authStore.hubEnabled.value) {
                    stopServerInternal()
                    _runtimeState.value = buildState(
                        isRunning = false,
                        ip = DeviceIpAddress.get(context),
                        port = CompanionHubServer.DEFAULT_START_PORT,
                        error = null,
                    )
                    return@launch
                }
                startServerInternal()
            }
        }
    }

    fun onActivityStop() {
        activityForeground = false
        ioScope.launch {
            synchronized(serverLock) {
                if (activityForeground) return@launch
                stopServerInternal()
                _runtimeState.value = buildState(
                    isRunning = false,
                    ip = null,
                    port = CompanionHubServer.DEFAULT_START_PORT,
                    error = null,
                )
            }
        }
    }

    fun setHubEnabled(enabled: Boolean) {
        authStore.setHubEnabled(enabled)
        ioScope.launch {
            synchronized(serverLock) {
                if (enabled && activityForeground) {
                    startServerInternal()
                } else {
                    stopServerInternal()
                    _runtimeState.value = buildState(
                        isRunning = false,
                        ip = if (activityForeground) DeviceIpAddress.get(context) else null,
                        port = CompanionHubServer.DEFAULT_START_PORT,
                        error = null,
                    )
                }
            }
        }
    }

    fun regeneratePin() {
        authStore.regeneratePin()
        val active = synchronized(serverLock) { server }
        val ip = _runtimeState.value.ipAddress
        _runtimeState.value = buildState(
            isRunning = active != null,
            ip = ip,
            port = active?.listeningPort ?: CompanionHubServer.DEFAULT_START_PORT,
            error = null,
        )
    }

    fun revokeAllDevices() {
        authStore.revokeAllDevices()
        val active = synchronized(serverLock) { server }
        val ip = _runtimeState.value.ipAddress
        _runtimeState.value = buildState(
            isRunning = active != null,
            ip = ip,
            port = active?.listeningPort ?: CompanionHubServer.DEFAULT_START_PORT,
            error = null,
        )
        showToast(R.string.companion_hub_toast_revoked)
    }

    private fun startServerInternal() {
        if (server != null) {
            val activePort = server!!.listeningPort
            val ip = DeviceIpAddress.get(context)
            _runtimeState.value = buildState(isRunning = true, ip = ip, port = activePort, error = null)
            return
        }
        val ip = DeviceIpAddress.get(context)
        if (ip.isNullOrBlank()) {
            _runtimeState.value = buildState(
                isRunning = false,
                ip = null,
                port = CompanionHubServer.DEFAULT_START_PORT,
                error = context.getString(R.string.companion_hub_no_lan),
            )
            return
        }
        val started = CompanionHubServer.startOnAvailablePort(
            authStore = authStore,
            callbacks = callbacks,
            startPort = CompanionHubServer.DEFAULT_START_PORT,
        )
        if (started == null) {
            _runtimeState.value = buildState(
                isRunning = false,
                ip = ip,
                port = CompanionHubServer.DEFAULT_START_PORT,
                error = context.getString(R.string.error_server_ports_unavailable),
            )
            return
        }
        server = started
        _runtimeState.value = buildState(isRunning = true, ip = ip, port = started.listeningPort, error = null)
    }

    private fun stopServerInternal() {
        runCatching { server?.stop() }
        server = null
    }

    private fun buildState(
        isRunning: Boolean,
        ip: String?,
        port: Int,
        error: String?,
    ): CompanionHubRuntimeState {
        val baseUrl = if (!ip.isNullOrBlank()) "http://$ip:$port" else null
        val pairUrl = baseUrl?.let { "$it/pair?code=${authStore.currentQrPairCode.value}" }
        return CompanionHubRuntimeState(
            isEnabled = authStore.hubEnabled.value,
            isRunning = isRunning,
            ipAddress = ip,
            port = port,
            baseUrl = baseUrl,
            pairUrl = pairUrl,
            pin = authStore.currentPin.value,
            pairedDeviceCount = authStore.pairedDeviceCount.value,
            errorMessage = error,
        )
    }

    private val callbacks = object : CompanionHubCallbacks {
        override fun getAddons(): List<HubAddonItem> = runBlocking {
            val urls = addonPreferences.installedAddonUrls.first()
            val states = addonPreferences.addonEnabledStates.first()
            val names = addonPreferences.userSetNames.first()
            urls.map { url ->
                HubAddonItem(
                    url = url,
                    name = names[url].orEmpty().ifBlank { url.substringAfter("://").substringBefore('/') },
                    enabled = states[url] ?: true,
                )
            }
        }

        override fun addAddon(url: String): HubActionResult = runBlocking {
            val cleaned = normalizeAddonUrl(url)
                ?: return@runBlocking HubActionResult(false, "URL addon harus diawali http://, https://, atau stremio://")
            val added = addonPreferences.addAddon(cleaned)
            if (added) {
                showToast(R.string.companion_hub_toast_addons_updated)
                HubActionResult(true, "Addon ditambahkan ke TV.")
            } else {
                HubActionResult(false, "Addon sudah ada atau profil terkunci.")
            }
        }

        override fun toggleAddon(url: String, enabled: Boolean): HubActionResult = runBlocking {
            val changed = addonPreferences.setAddonEnabled(url, enabled)
            if (changed) {
                showToast(R.string.companion_hub_toast_addons_updated)
            }
            HubActionResult(true, if (enabled) "Addon diaktifkan." else "Addon dimatikan.")
        }

        override fun reorderAddons(urls: List<String>): HubActionResult = runBlocking {
            if (urls.isEmpty()) return@runBlocking HubActionResult(false, "Daftar addon kosong.")
            val changed = addonPreferences.setAddonOrder(urls)
            if (changed) showToast(R.string.companion_hub_toast_addons_updated)
            HubActionResult(true, "Urutan addon diperbarui.")
        }

        override fun removeAddon(url: String): HubActionResult = runBlocking {
            val removed = addonPreferences.removeAddon(url)
            if (removed) {
                showToast(R.string.companion_hub_toast_addons_updated)
                HubActionResult(true, "Addon dihapus dari TV.")
            } else {
                HubActionResult(false, "Addon tidak ditemukan.")
            }
        }

        override fun getVisuals(): HubVisualsSnapshot = runBlocking {
            val poster = layoutPreferenceDataStore.customPosterUrlPattern.first()
            val badge = streamBadgeSettingsDataStore.settings.first()
            val rules = badge.rules.normalized()
            HubVisualsSnapshot(
                customPosterPattern = poster,
                showFileSizeBadges = badge.showFileSizeBadges,
                badgePlacement = badge.badgePlacement.name,
                badgeImports = rules.imports.map { imp ->
                    HubBadgeImportItem(
                        sourceUrl = imp.sourceUrl,
                        name = "${imp.enabledFilterCount} rules",
                        active = imp.isActive,
                    )
                },
            )
        }

        override fun savePosterPattern(pattern: String): HubActionResult = runBlocking {
            layoutPreferenceDataStore.setCustomPosterUrlPattern(pattern.trim())
            showToast(R.string.companion_hub_toast_visuals_updated)
            HubActionResult(true, if (pattern.isBlank()) "Custom poster dikosongkan." else "Custom poster disimpan.")
        }

        override fun importBadge(sourceUrl: String, payload: String): HubActionResult = runBlocking {
            val rawUrl = sourceUrl.trim()
            if (rawUrl.isBlank() && payload.isBlank()) {
                return@runBlocking HubActionResult(false, "Masukkan URL badge JSON.")
            }
            if (payload.isBlank() &&
                !rawUrl.startsWith("http://", ignoreCase = true) &&
                !rawUrl.startsWith("https://", ignoreCase = true)
            ) {
                return@runBlocking HubActionResult(false, "URL badge harus diawali http:// atau https://.")
            }
            val current = streamBadgeSettingsDataStore.settings.first()
            val currentRules = current.rules.normalized()
            val keyUrl = rawUrl.ifBlank { "Pasted badge rules" }
            val exists = currentRules.imports.any { it.sourceUrl.equals(keyUrl, ignoreCase = true) }
            if (!exists && currentRules.imports.size >= STREAM_BADGE_IMPORT_LIMIT) {
                return@runBlocking HubActionResult(false, "Maksimal $STREAM_BADGE_IMPORT_LIMIT URL badge.")
            }
            return@runBlocking try {
                val text = payload.ifBlank { fetchUrlText(keyUrl) }
                val parsedImport = StreamBadgeRulesParser.parse(sourceUrl = keyUrl, payload = text)
                val updated = current.copy(rules = currentRules.upsert(parsedImport, activate = true))
                streamBadgeSettingsDataStore.setSettings(updated)
                showToast(R.string.companion_hub_toast_visuals_updated)
                HubActionResult(true, "Stream badge berhasil diimpor.")
            } catch (e: Exception) {
                HubActionResult(false, e.message ?: "Gagal mengimpor stream badge.")
            }
        }

        override fun setActiveBadge(sourceUrl: String): HubActionResult = runBlocking {
            val current = streamBadgeSettingsDataStore.settings.first()
            val updated = current.copy(rules = current.rules.normalized().setActiveSource(sourceUrl))
            streamBadgeSettingsDataStore.setSettings(updated)
            showToast(R.string.companion_hub_toast_visuals_updated)
            HubActionResult(true, "Stream badge aktif diperbarui.")
        }

        override fun deleteBadge(sourceUrl: String): HubActionResult = runBlocking {
            val current = streamBadgeSettingsDataStore.settings.first()
            val updated = current.copy(rules = current.rules.normalized().removeSource(sourceUrl))
            streamBadgeSettingsDataStore.setSettings(updated)
            showToast(R.string.companion_hub_toast_visuals_updated)
            HubActionResult(true, "Stream badge dihapus.")
        }

        override fun updateBadgeOptions(showFileSizeBadges: Boolean, badgePlacement: String): HubActionResult = runBlocking {
            val current = streamBadgeSettingsDataStore.settings.first()
            val placement = StreamBadgePlacement.entries.firstOrNull {
                it.name.equals(badgePlacement, ignoreCase = true)
            } ?: current.badgePlacement
            streamBadgeSettingsDataStore.setSettings(
                current.copy(showFileSizeBadges = showFileSizeBadges, badgePlacement = placement),
            )
            showToast(R.string.companion_hub_toast_visuals_updated)
            HubActionResult(true, "Opsi stream badge disimpan.")
        }

        override fun exportBackupJson(): String = localBackupEngine.exportCurrentBackupJson()

        override fun applyBackupPayload(payload: LocalBackupPayload): HubActionResult = runBlocking {
            try {
                localBackupEngine.applyBackupPayload(payload)
                showToast(R.string.companion_hub_toast_backup_restored)
                HubActionResult(true, "Restore berhasil diterapkan di TV.")
            } catch (e: Exception) {
                HubActionResult(false, e.message ?: "Gagal menerapkan restore.")
            }
        }
    }

    private fun normalizeAddonUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.startsWith("stremio://", ignoreCase = true)) {
            "https://" + trimmed.removePrefix("stremio://").removePrefix("STREMIO://")
        } else {
            trimmed
        }
        return normalized.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
    }

    private fun fetchUrlText(url: String): String {
        val req = Request.Builder().url(url).get().build()
        badgeClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalArgumentException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun showToast(resId: Int) {
        mainHandler.post {
            runCatching {
                Toast.makeText(context, context.getString(resId), Toast.LENGTH_SHORT).show()
            }
        }
    }
}
