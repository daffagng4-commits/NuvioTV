package com.nuvio.tv.core.server

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.domain.model.AppFont
import com.nuvio.tv.domain.model.AppTheme
import com.nuvio.tv.domain.model.HomeLayout

/**
 * Pure JVM serializer and strict validator for token-free local backup JSON files.
 * Only explicitly allowlisted fields are exported or accepted on restore.
 */
object LocalBackupSerializer {
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_BACKUP_PAYLOAD_BYTES = 512 * 1024
    const val MAX_ADDON_URLS = 200

    private val gson = GsonBuilder().setPrettyPrinting().create()

    // Strictly non-entitlement standard themes (excludes CUSTOM and supporter themes).
    val STANDARD_THEME_NAMES: Set<String> = setOf(
        AppTheme.WHITE.name,
        AppTheme.CRIMSON.name,
        AppTheme.OCEAN.name,
        AppTheme.VIOLET.name,
        AppTheme.EMERALD.name,
        AppTheme.AMBER.name,
        AppTheme.ROSE.name,
    )

    val ALLOWED_PLAYER_ENGINES: Set<String> = InternalPlayerEngine.entries.map { it.name }.toSet()
    val ALLOWED_SAMPLING_MODES: Set<String> = setOf("OFF", "LOW", "HIGH")
    val ALLOWED_HOME_LAYOUTS: Set<String> = HomeLayout.entries.map { it.name }.toSet()
    val ALLOWED_APP_FONTS: Set<String> = AppFont.entries.map { it.name }.toSet()
    val ALLOWED_AUTOSYNC_TOLERANCES: Set<Int> = setOf(0, 100, 200, 300, 400, 500)
    val ALLOWED_NIGHT_MODES: Set<String> = setOf("OFF", "LIGHT", "MEDIUM", "STRONG")

    fun sanitizeForExport(payload: LocalBackupPayload): LocalBackupPayload {
        val cleanAddons = payload.addons?.let { section ->
            val cleanUrls = section.urls
                .map { it.trim() }
                .filter(::isValidHttpUrl)
                .distinctBy { it.lowercase() }
            val allowedUrlKeys = cleanUrls.toSet()
            val cleanStates = section.enabledStates
                .mapKeys { (url, _) -> url.trim() }
                .filterKeys { key -> key in allowedUrlKeys }
            AddonsBackupSection(urls = cleanUrls, enabledStates = cleanStates)
        }

        val cleanPlayer = payload.player?.let { section ->
            PlayerBackupSection(
                internalPlayerEngine = section.internalPlayerEngine?.takeIf { it in ALLOWED_PLAYER_ENGINES },
                useLibass = section.useLibass,
                subtitlePreferredLanguage = section.subtitlePreferredLanguage?.trim()?.takeIf { it.isNotEmpty() },
                subtitleSecondaryLanguage = section.subtitleSecondaryLanguage?.trim()?.takeIf { it.isNotEmpty() },
                subtitleSize = section.subtitleSize?.coerceIn(50, 200),
                subtitleVerticalOffset = section.subtitleVerticalOffset?.coerceIn(-20, 50),
                subtitleBold = section.subtitleBold,
                subtitleTextColor = section.subtitleTextColor,
                subtitleBackgroundColor = section.subtitleBackgroundColor,
                subtitleOutlineEnabled = section.subtitleOutlineEnabled,
                subtitleOutlineColor = section.subtitleOutlineColor,
                subtitleOutlineWidth = section.subtitleOutlineWidth?.coerceIn(1, 5),
                autoSyncEnabled = section.autoSyncEnabled,
                autoSyncAggressiveMode = section.autoSyncAggressiveMode,
                autoSyncToleranceMs = section.autoSyncToleranceMs?.takeIf { it in ALLOWED_AUTOSYNC_TOLERANCES },
                audioSyncFallbackEnabled = section.audioSyncFallbackEnabled,
                audioSyncSamplingMode = section.audioSyncSamplingMode?.takeIf { it in ALLOWED_SAMPLING_MODES },
                autoFailoverStreamEnabled = section.autoFailoverStreamEnabled,
                easyModeEnabled = section.easyModeEnabled,
                subtitleAutoTranslateEnabled = section.subtitleAutoTranslateEnabled,
                audioNightMode = section.audioNightMode?.takeIf { it in ALLOWED_NIGHT_MODES },
                audioCenterMixLevelDb = section.audioCenterMixLevelDb?.coerceIn(-12, 12),
                scheduledNightModeEnabled = section.scheduledNightModeEnabled,
                scheduledNightModeStartHour = section.scheduledNightModeStartHour?.coerceIn(0, 23),
                scheduledNightModeEndHour = section.scheduledNightModeEndHour?.coerceIn(0, 23),
                confirmBackToExitEnabled = section.confirmBackToExitEnabled,
                oledPauseDimmerEnabled = section.oledPauseDimmerEnabled,
            )
        }

        val cleanLayout = payload.layoutAndTheme?.let { section ->
            LayoutThemeBackupSection(
                homeLayout = section.homeLayout?.takeIf { it in ALLOWED_HOME_LAYOUTS },
                appTheme = section.appTheme?.takeIf { it in STANDARD_THEME_NAMES },
                appFont = section.appFont?.takeIf { it in ALLOWED_APP_FONTS },
                amoledMode = section.amoledMode,
                heroSectionEnabled = section.heroSectionEnabled,
                sidebarCollapsedByDefault = section.sidebarCollapsedByDefault,
                modernSidebarEnabled = section.modernSidebarEnabled,
                modernLandscapePostersEnabled = section.modernLandscapePostersEnabled,
                continueWatchingEnabled = section.continueWatchingEnabled,
                posterLabelsEnabled = section.posterLabelsEnabled,
                rgb565Enabled = section.rgb565Enabled,
                hardwareBitmapsEnabled = section.hardwareBitmapsEnabled,
                memoryOnlyVerticalScroll = section.memoryOnlyVerticalScroll,
                modernSidebarBlurEnabled = section.modernSidebarBlurEnabled,
            )
        }

        val cleanIptv = payload.iptvPreferences?.let(::sanitizeIptvPreferences)

        return LocalBackupPayload(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            exportedAtUtc = payload.exportedAtUtc,
            appVersion = payload.appVersion,
            addons = cleanAddons,
            player = cleanPlayer,
            layoutAndTheme = cleanLayout,
            iptvPreferences = cleanIptv,
        )
    }

    fun encode(payload: LocalBackupPayload): String =
        gson.toJson(sanitizeForExport(payload))

    fun parseAndValidate(rawJson: String): LocalBackupValidationResult {
        if (rawJson.isBlank()) {
            return LocalBackupValidationResult.Invalid("File backup kosong.")
        }
        val byteSize = rawJson.toByteArray(Charsets.UTF_8).size
        if (byteSize > MAX_BACKUP_PAYLOAD_BYTES) {
            return LocalBackupValidationResult.Invalid(
                "Ukuran file backup terlalu besar (maksimal ${MAX_BACKUP_PAYLOAD_BYTES / 1024} KB)."
            )
        }

        val root = try {
            JsonParser.parseString(rawJson)
        } catch (_: JsonSyntaxException) {
            return LocalBackupValidationResult.Invalid("Format JSON tidak valid.")
        } catch (_: Exception) {
            return LocalBackupValidationResult.Invalid("Gagal membaca file JSON backup.")
        }

        if (!root.isJsonObject) {
            return LocalBackupValidationResult.Invalid("Isi backup harus berupa objek JSON.")
        }

        val obj = root.asJsonObject
        val schemaEl = obj.get("schemaVersion")
            ?: return LocalBackupValidationResult.Invalid("Field schemaVersion tidak ditemukan.")
        val schemaVersion = runCatching {
            if (!schemaEl.isJsonPrimitive || !schemaEl.asJsonPrimitive.isNumber) null
            else schemaEl.asInt
        }.getOrNull()
            ?: return LocalBackupValidationResult.Invalid("Nilai schemaVersion harus berupa angka.")
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            return LocalBackupValidationResult.Invalid(
                "Versi schema backup ($schemaVersion) tidak didukung (didukung: $CURRENT_SCHEMA_VERSION)."
            )
        }

        val parsed = try {
            gson.fromJson(obj, LocalBackupPayload::class.java)
        } catch (_: Exception) {
            return LocalBackupValidationResult.Invalid("Struktur field backup tidak sesuai.")
        } ?: return LocalBackupValidationResult.Invalid("Data backup tidak terbaca.")

        if (parsed.addons == null &&
            parsed.player == null &&
            parsed.layoutAndTheme == null &&
            parsed.iptvPreferences == null
        ) {
            return LocalBackupValidationResult.Invalid(
                "Backup tidak memiliki bagian data yang dapat dipulihkan (addons / player / layoutAndTheme / iptvPreferences)."
            )
        }

        val validatedAddons = parsed.addons?.let { section ->
            if (section.urls.size > MAX_ADDON_URLS) {
                return LocalBackupValidationResult.Invalid(
                    "Jumlah addon melebihi batas maksimal ($MAX_ADDON_URLS)."
                )
            }
            val cleanedUrls = ArrayList<String>(section.urls.size)
            val seen = HashSet<String>()
            for (rawUrl in section.urls) {
                val url = rawUrl.trim()
                if (!isValidHttpUrl(url)) {
                    return LocalBackupValidationResult.Invalid(
                        "URL addon tidak valid (harus diawali http:// atau https://): $url"
                    )
                }
                if (seen.add(url.lowercase())) {
                    cleanedUrls.add(url)
                }
            }
            val cleanedUrlSet = cleanedUrls.toSet()
            val cleanedStates = section.enabledStates
                .mapKeys { (k, _) -> k.trim() }
                .filterKeys { it in cleanedUrlSet }
            AddonsBackupSection(urls = cleanedUrls, enabledStates = cleanedStates)
        }

        val validatedPlayer = parsed.player?.let { section ->
            if (section.internalPlayerEngine != null && section.internalPlayerEngine !in ALLOWED_PLAYER_ENGINES) {
                return LocalBackupValidationResult.Invalid(
                    "Engine player tidak dikenal: ${section.internalPlayerEngine}"
                )
            }
            if (section.audioSyncSamplingMode != null && section.audioSyncSamplingMode !in ALLOWED_SAMPLING_MODES) {
                return LocalBackupValidationResult.Invalid(
                    "Mode sampling Audio Sync tidak dikenal: ${section.audioSyncSamplingMode}"
                )
            }
            if (section.subtitleSize != null && section.subtitleSize !in 50..200) {
                return LocalBackupValidationResult.Invalid(
                    "Ukuran subtitle harus di antara 50 sampai 200."
                )
            }
            if (section.subtitleVerticalOffset != null && section.subtitleVerticalOffset !in -20..50) {
                return LocalBackupValidationResult.Invalid(
                    "Posisi vertikal subtitle harus di antara -20 sampai 50."
                )
            }
            if (section.subtitleOutlineWidth != null && section.subtitleOutlineWidth !in 1..5) {
                return LocalBackupValidationResult.Invalid(
                    "Ketebalan garis tepi subtitle harus di antara 1 sampai 5."
                )
            }
            if (section.autoSyncToleranceMs != null && section.autoSyncToleranceMs !in ALLOWED_AUTOSYNC_TOLERANCES) {
                return LocalBackupValidationResult.Invalid(
                    "Toleransi AutoSync tidak valid: ${section.autoSyncToleranceMs}"
                )
            }
            if (section.audioNightMode != null && section.audioNightMode !in ALLOWED_NIGHT_MODES) {
                return LocalBackupValidationResult.Invalid(
                    "Mode malam audio tidak valid: ${section.audioNightMode}"
                )
            }
            if (section.scheduledNightModeStartHour != null && section.scheduledNightModeStartHour !in 0..23) {
                return LocalBackupValidationResult.Invalid(
                    "Jam mulai Night Mode terjadwal harus 0..23."
                )
            }
            if (section.scheduledNightModeEndHour != null && section.scheduledNightModeEndHour !in 0..23) {
                return LocalBackupValidationResult.Invalid(
                    "Jam selesai Night Mode terjadwal harus 0..23."
                )
            }
            section
        }

        val validatedLayout = parsed.layoutAndTheme?.let { section ->
            if (section.homeLayout != null && section.homeLayout !in ALLOWED_HOME_LAYOUTS) {
                return LocalBackupValidationResult.Invalid(
                    "Layout Home tidak dikenal: ${section.homeLayout}"
                )
            }
            if (section.appFont != null && section.appFont !in ALLOWED_APP_FONTS) {
                return LocalBackupValidationResult.Invalid(
                    "Font aplikasi tidak dikenal: ${section.appFont}"
                )
            }
            if (section.appTheme != null && section.appTheme !in STANDARD_THEME_NAMES) {
                return LocalBackupValidationResult.Invalid(
                    "Tema tidak diizinkan dalam backup lokal (hanya tema standar non-entitlement): ${section.appTheme}"
                )
            }
            section
        }

        val validatedIptv = parsed.iptvPreferences?.let(::sanitizeIptvPreferences)

        val sanitizedPayload = LocalBackupPayload(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            exportedAtUtc = parsed.exportedAtUtc,
            appVersion = parsed.appVersion,
            addons = validatedAddons,
            player = validatedPlayer,
            layoutAndTheme = validatedLayout,
            iptvPreferences = validatedIptv,
        )
        val summary = LocalBackupSummary(
            addonCount = validatedAddons?.urls?.size ?: 0,
            hasAddonsSection = validatedAddons != null,
            hasPlayerSection = validatedPlayer != null,
            hasLayoutThemeSection = validatedLayout != null,
            hasIptvPreferencesSection = validatedIptv != null,
            iptvFavoriteCount = validatedIptv?.favorites?.size ?: 0,
            iptvHiddenCategoryCount = validatedIptv?.hiddenCategoryIds?.size ?: 0,
            exportedAtUtc = sanitizedPayload.exportedAtUtc,
            appVersion = sanitizedPayload.appVersion,
        )
        return LocalBackupValidationResult.Valid(sanitizedPayload, summary)
    }

    private fun sanitizeIptvPreferences(section: IptvPreferencesBackupSection): IptvPreferencesBackupSection {
        val cleanFavorites = section.favorites
            .mapNotNull { item ->
                val name = item.name.trim()
                val categoryId = item.categoryId.trim()
                if (item.streamId <= 0 || name.isEmpty() || name.length > 160 || categoryId.isEmpty() || categoryId.length > 64) {
                    return@mapNotNull null
                }
                val safeIcon = item.streamIcon?.trim()?.takeIf { icon ->
                    isValidHttpUrl(icon) &&
                        !icon.contains('@') &&
                        !icon.contains("username=", ignoreCase = true) &&
                        !icon.contains("password=", ignoreCase = true) &&
                        !icon.contains("/live/", ignoreCase = true)
                }
                IptvFavoriteBackupItem(
                    streamId = item.streamId,
                    name = name,
                    categoryId = categoryId,
                    streamIcon = safeIcon,
                )
            }
            .distinctBy { it.streamId }
            .take(500)
        val cleanHidden = section.hiddenCategoryIds
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 64 }
            .distinct()
            .take(500)
        return IptvPreferencesBackupSection(
            favorites = cleanFavorites,
            hiddenCategoryIds = cleanHidden,
        )
    }

    private fun isValidHttpUrl(value: String): Boolean {
        if (value.isBlank()) return false
        return value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
    }
}
