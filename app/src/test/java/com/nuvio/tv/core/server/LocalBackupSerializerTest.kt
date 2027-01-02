package com.nuvio.tv.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalBackupSerializerTest {

    private fun sampleFullPayload() = LocalBackupPayload(
        schemaVersion = LocalBackupSerializer.CURRENT_SCHEMA_VERSION,
        exportedAtUtc = "2026-12-30T00:00:00Z",
        appVersion = "1.1.108",
        addons = AddonsBackupSection(
            urls = listOf("https://addon-one.example.com", "https://addon-two.example.com"),
            enabledStates = mapOf(
                "https://addon-one.example.com" to true,
                "https://addon-two.example.com" to false,
            ),
        ),
        player = PlayerBackupSection(
            internalPlayerEngine = "EXOPLAYER",
            useLibass = true,
            subtitlePreferredLanguage = "id",
            subtitleSecondaryLanguage = "en",
            subtitleSize = 120,
            subtitleVerticalOffset = 5,
            subtitleBold = false,
            subtitleTextColor = -1,
            subtitleBackgroundColor = 0,
            subtitleOutlineEnabled = true,
            subtitleOutlineColor = -16777216,
            subtitleOutlineWidth = 2,
            autoSyncEnabled = true,
            autoSyncAggressiveMode = true,
            autoSyncToleranceMs = 200,
            audioSyncFallbackEnabled = true,
            audioSyncSamplingMode = "LOW",
            autoFailoverStreamEnabled = false,
            easyModeEnabled = true,
            subtitleAutoTranslateEnabled = true,
            audioNightMode = "LIGHT",
            audioCenterMixLevelDb = 4,
            scheduledNightModeEnabled = true,
            scheduledNightModeStartHour = 22,
            scheduledNightModeEndHour = 6,
            confirmBackToExitEnabled = true,
            oledPauseDimmerEnabled = true,
        ),
        layoutAndTheme = LayoutThemeBackupSection(
            homeLayout = "MODERN",
            appTheme = "WHITE",
            appFont = "INTER",
            amoledMode = false,
            heroSectionEnabled = true,
            sidebarCollapsedByDefault = false,
            modernSidebarEnabled = true,
            modernLandscapePostersEnabled = false,
            continueWatchingEnabled = true,
            posterLabelsEnabled = true,
            rgb565Enabled = true,
            hardwareBitmapsEnabled = false,
            memoryOnlyVerticalScroll = true,
            modernSidebarBlurEnabled = false,
        ),
        iptvPreferences = IptvPreferencesBackupSection(
            favorites = listOf(
                IptvFavoriteBackupItem(
                    streamId = 101,
                    name = "News One HD",
                    categoryId = "cat-1",
                    streamIcon = "https://img.example.com/news.png",
                ),
            ),
            hiddenCategoryIds = listOf("cat-99"),
        ),
    )

    @Test
    fun roundTripFullPayloadSucceedsAndContainsNoSecrets() {
        val fakeTmdbKey = "FAKE_TMDB_USER_KEY_9876543210ABCD"
        com.nuvio.tv.core.tmdb.TmdbUserKeyStore.setUserKeyForTest(fakeTmdbKey)
        val json = try {
            LocalBackupSerializer.encode(sampleFullPayload())
        } finally {
            com.nuvio.tv.core.tmdb.TmdbUserKeyStore.setUserKeyForTest(null)
        }
        val lower = json.lowercase()
        val forbidden = listOf(
            "token", "secret", "password", "trakt", "simkl",
            "mdblist", "debrid", "supabase", "entitlement", "apikey", "gemini",
            "tmdb", "tmdb_api_key", "xtream", "companion", "hubtoken", "pairedtokens", fakeTmdbKey.lowercase(),
        )
        for (term in forbidden) {
            assertFalse("Backup JSON must not leak '$term'", lower.contains(term))
        }

        val result = LocalBackupSerializer.parseAndValidate(json)
        assertTrue(result is LocalBackupValidationResult.Valid)
        val valid = result as LocalBackupValidationResult.Valid
        assertEquals(2, valid.summary.addonCount)
        assertTrue(valid.summary.hasAddonsSection)
        assertTrue(valid.summary.hasPlayerSection)
        assertTrue(valid.summary.hasLayoutThemeSection)
        assertEquals("EXOPLAYER", valid.payload.player?.internalPlayerEngine)
        assertEquals("LOW", valid.payload.player?.audioSyncSamplingMode)
        assertEquals(false, valid.payload.player?.autoFailoverStreamEnabled)
        assertEquals(true, valid.payload.player?.easyModeEnabled)
        assertEquals(true, valid.payload.player?.subtitleAutoTranslateEnabled)
        assertEquals("LIGHT", valid.payload.player?.audioNightMode)
        assertEquals(4, valid.payload.player?.audioCenterMixLevelDb)
        assertEquals(true, valid.payload.player?.scheduledNightModeEnabled)
        assertEquals(22, valid.payload.player?.scheduledNightModeStartHour)
        assertEquals(6, valid.payload.player?.scheduledNightModeEndHour)
        assertEquals(true, valid.payload.player?.confirmBackToExitEnabled)
        assertEquals(true, valid.payload.player?.oledPauseDimmerEnabled)
        assertTrue(valid.summary.hasIptvPreferencesSection)
        assertEquals(1, valid.summary.iptvFavoriteCount)
        assertEquals(1, valid.summary.iptvHiddenCategoryCount)
        assertEquals("News One HD", valid.payload.iptvPreferences?.favorites?.firstOrNull()?.name)
        assertEquals(listOf("cat-99"), valid.payload.iptvPreferences?.hiddenCategoryIds)
        assertEquals(true, valid.payload.layoutAndTheme?.rgb565Enabled)
        assertEquals(false, valid.payload.layoutAndTheme?.hardwareBitmapsEnabled)
        assertEquals(true, valid.payload.layoutAndTheme?.memoryOnlyVerticalScroll)
        assertEquals(false, valid.payload.layoutAndTheme?.modernSidebarBlurEnabled)
        assertEquals("WHITE", valid.payload.layoutAndTheme?.appTheme)
    }

    @Test
    fun exportStripsSupporterAndCustomThemes() {
        val payload = sampleFullPayload().copy(
            layoutAndTheme = LayoutThemeBackupSection(appTheme = "GOLD", homeLayout = "MODERN"),
        )
        val json = LocalBackupSerializer.encode(payload)
        assertFalse(json.contains("GOLD"))
        val valid = LocalBackupSerializer.parseAndValidate(json) as LocalBackupValidationResult.Valid
        assertNull(valid.payload.layoutAndTheme?.appTheme)
    }

    @Test
    fun partialRestoreAddonsOnlyIsValid() {
        val json = """
            {
              "schemaVersion": 1,
              "addons": {
                "urls": ["https://example.org/addon"]
              }
            }
        """.trimIndent()
        val result = LocalBackupSerializer.parseAndValidate(json)
        assertTrue(result is LocalBackupValidationResult.Valid)
        val valid = result as LocalBackupValidationResult.Valid
        assertTrue(valid.summary.hasAddonsSection)
        assertFalse(valid.summary.hasPlayerSection)
        assertFalse(valid.summary.hasLayoutThemeSection)
        assertEquals(1, valid.summary.addonCount)
    }

    @Test
    fun legacyBackupWithoutEasyModeRemainsValid() {
        val json = """
            {
              "schemaVersion": 1,
              "player": {
                "internalPlayerEngine": "EXOPLAYER"
              }
            }
        """.trimIndent()
        val result = LocalBackupSerializer.parseAndValidate(json)
        assertTrue(result is LocalBackupValidationResult.Valid)
        val valid = result as LocalBackupValidationResult.Valid
        assertNull(valid.payload.player?.easyModeEnabled)
    }

    @Test
    fun roundTripEasyModeFalseAndDropsUnknownSecretFields() {
        val rawWithSecrets = """
            {
              "schemaVersion": 1,
              "geminiApiKey": "FAKE_GEMINI_KEY",
              "tmdbApiKey": "FAKE_TMDB_KEY",
              "accessToken": "FAKE_TOKEN",
              "clientSecret": "FAKE_SECRET",
              "player": {
                "easyModeEnabled": false
              }
            }
        """.trimIndent()
        val parsed = LocalBackupSerializer.parseAndValidate(rawWithSecrets)
        assertTrue(parsed is LocalBackupValidationResult.Valid)
        val valid = parsed as LocalBackupValidationResult.Valid
        assertEquals(false, valid.payload.player?.easyModeEnabled)
        val reEncoded = LocalBackupSerializer.encode(valid.payload).lowercase()
        for (term in listOf("gemini", "tmdb", "apikey", "token", "secret")) {
            assertFalse("Re-encoded JSON must drop '$term'", reEncoded.contains(term))
        }
    }

    @Test
    fun rejectsMalformedJsonAndUnknownSchemaVersion() {
        assertTrue(LocalBackupSerializer.parseAndValidate("{broken") is LocalBackupValidationResult.Invalid)
        assertTrue(
            LocalBackupSerializer.parseAndValidate("""{"schemaVersion":99,"addons":{"urls":[]}}""")
                is LocalBackupValidationResult.Invalid
        )
        assertTrue(
            LocalBackupSerializer.parseAndValidate("""{"schemaVersion":1}""")
                is LocalBackupValidationResult.Invalid
        )
    }

    @Test
    fun rejectsOversizedPayload() {
        val huge = "x".repeat(LocalBackupSerializer.MAX_BACKUP_PAYLOAD_BYTES + 10)
        assertTrue(LocalBackupSerializer.parseAndValidate(huge) is LocalBackupValidationResult.Invalid)
    }

    @Test
    fun rejectsInvalidAddonUrlAndOutOfRangePlayerFieldsAndSupporterTheme() {
        val badUrl = """{"schemaVersion":1,"addons":{"urls":["ftp://bad.example.com"]}}"""
        assertTrue(LocalBackupSerializer.parseAndValidate(badUrl) is LocalBackupValidationResult.Invalid)

        val badSize = """{"schemaVersion":1,"player":{"subtitleSize":999}}"""
        assertTrue(LocalBackupSerializer.parseAndValidate(badSize) is LocalBackupValidationResult.Invalid)

        val badTolerance = """{"schemaVersion":1,"player":{"autoSyncToleranceMs":999}}"""
        assertTrue(LocalBackupSerializer.parseAndValidate(badTolerance) is LocalBackupValidationResult.Invalid)

        val badEngine = """{"schemaVersion":1,"player":{"internalPlayerEngine":"UNKNOWN"}}"""
        assertTrue(LocalBackupSerializer.parseAndValidate(badEngine) is LocalBackupValidationResult.Invalid)

        val supporterTheme = """{"schemaVersion":1,"layoutAndTheme":{"appTheme":"GOLD"}}"""
        assertTrue(LocalBackupSerializer.parseAndValidate(supporterTheme) is LocalBackupValidationResult.Invalid)

        val customTheme = """{"schemaVersion":1,"layoutAndTheme":{"appTheme":"CUSTOM"}}"""
        assertTrue(LocalBackupSerializer.parseAndValidate(customTheme) is LocalBackupValidationResult.Invalid)
    }

    @Test
    fun iptvPreferencesStripCredentialLikeIconsAndStaySecretFree() {
        val raw = """
            {
              "schemaVersion": 1,
              "iptvPreferences": {
                "favorites": [
                  {
                    "streamId": 77,
                    "name": "Sports HD",
                    "categoryId": "sports",
                    "streamIcon": "http://bad.example/live/user/pass/77.png"
                  }
                ],
                "hiddenCategoryIds": ["adult", "adult", "  "]
              }
            }
        """.trimIndent()
        val parsed = LocalBackupSerializer.parseAndValidate(raw) as LocalBackupValidationResult.Valid
        assertEquals(1, parsed.summary.iptvFavoriteCount)
        assertNull(parsed.payload.iptvPreferences?.favorites?.first()?.streamIcon)
        assertEquals(listOf("adult"), parsed.payload.iptvPreferences?.hiddenCategoryIds)
    }
}
