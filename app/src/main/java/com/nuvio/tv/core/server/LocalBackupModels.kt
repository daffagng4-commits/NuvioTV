package com.nuvio.tv.core.server

/**
 * Versioned, token-free local backup schema for Nuvio TV.
 * Strictly excludes all accounts, tokens, API keys, Debrid/Trakt/SIMKL/MDBList/Supabase
 * credentials, and supporter entitlements.
 */
data class LocalBackupPayload(
    val schemaVersion: Int = LocalBackupSerializer.CURRENT_SCHEMA_VERSION,
    val exportedAtUtc: String = "",
    val appVersion: String = "",
    val addons: AddonsBackupSection? = null,
    val player: PlayerBackupSection? = null,
    val layoutAndTheme: LayoutThemeBackupSection? = null,
)

data class AddonsBackupSection(
    val urls: List<String> = emptyList(),
    val enabledStates: Map<String, Boolean> = emptyMap(),
)

data class PlayerBackupSection(
    val internalPlayerEngine: String? = null,
    val useLibass: Boolean? = null,
    val subtitlePreferredLanguage: String? = null,
    val subtitleSecondaryLanguage: String? = null,
    val subtitleSize: Int? = null,
    val subtitleVerticalOffset: Int? = null,
    val subtitleBold: Boolean? = null,
    val subtitleTextColor: Int? = null,
    val subtitleBackgroundColor: Int? = null,
    val subtitleOutlineEnabled: Boolean? = null,
    val subtitleOutlineColor: Int? = null,
    val subtitleOutlineWidth: Int? = null,
    val autoSyncEnabled: Boolean? = null,
    val autoSyncAggressiveMode: Boolean? = null,
    val autoSyncToleranceMs: Int? = null,
    val audioSyncFallbackEnabled: Boolean? = null,
    val audioSyncSamplingMode: String? = null,
    val autoFailoverStreamEnabled: Boolean? = null,
    val easyModeEnabled: Boolean? = null,
    val subtitleAutoTranslateEnabled: Boolean? = null,
    val audioNightMode: String? = null,
    val audioCenterMixLevelDb: Int? = null,
    val scheduledNightModeEnabled: Boolean? = null,
    val scheduledNightModeStartHour: Int? = null,
    val scheduledNightModeEndHour: Int? = null,
    val confirmBackToExitEnabled: Boolean? = null,
)

data class LayoutThemeBackupSection(
    val homeLayout: String? = null,
    val appTheme: String? = null,
    val appFont: String? = null,
    val amoledMode: Boolean? = null,
    val heroSectionEnabled: Boolean? = null,
    val sidebarCollapsedByDefault: Boolean? = null,
    val modernSidebarEnabled: Boolean? = null,
    val modernLandscapePostersEnabled: Boolean? = null,
    val continueWatchingEnabled: Boolean? = null,
    val posterLabelsEnabled: Boolean? = null,
    val rgb565Enabled: Boolean? = null,
    val hardwareBitmapsEnabled: Boolean? = null,
    val memoryOnlyVerticalScroll: Boolean? = null,
    val modernSidebarBlurEnabled: Boolean? = null,
)

data class LocalBackupSummary(
    val addonCount: Int,
    val hasAddonsSection: Boolean,
    val hasPlayerSection: Boolean,
    val hasLayoutThemeSection: Boolean,
    val exportedAtUtc: String,
    val appVersion: String,
)

sealed interface LocalBackupValidationResult {
    data class Valid(
        val payload: LocalBackupPayload,
        val summary: LocalBackupSummary,
    ) : LocalBackupValidationResult

    data class Invalid(val message: String) : LocalBackupValidationResult
}
