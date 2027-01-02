package com.nuvio.tv.core.server

import android.content.SharedPreferences
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CompanionHubServerTest {
    private lateinit var authStore: CompanionHubAuthStore
    private lateinit var server: CompanionHubServer
    private lateinit var client: OkHttpClient
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val addons = mutableListOf(HubAddonItem("https://a.example", "Addon A", true))

    @Before
    fun setUp() {
        CompanionHubSearchBridge.resetForTest()
        authStore = CompanionHubAuthStore(SimplePrefs())
        server = CompanionHubServer.startOnAvailablePort(
            authStore = authStore,
            callbacks = object : CompanionHubCallbacks {
                override fun getAddons(): List<HubAddonItem> = addons.toList()
                override fun addAddon(url: String): HubActionResult {
                    addons.add(HubAddonItem(url, "New", true))
                    return HubActionResult(true, "Added")
                }
                override fun toggleAddon(url: String, enabled: Boolean) = HubActionResult(true, "Toggled")
                override fun reorderAddons(urls: List<String>) = HubActionResult(true, "Reordered")
                override fun removeAddon(url: String) = HubActionResult(true, "Removed")
                override fun getVisuals() = HubVisualsSnapshot("https://rpdb/{id}.jpg", true, "BOTTOM", emptyList())
                override fun savePosterPattern(pattern: String) = HubActionResult(true, "Saved")
                override fun importBadge(sourceUrl: String, payload: String) = HubActionResult(true, "Imported")
                override fun setActiveBadge(sourceUrl: String) = HubActionResult(true, "Active")
                override fun deleteBadge(sourceUrl: String) = HubActionResult(true, "Deleted")
                override fun updateBadgeOptions(showFileSizeBadges: Boolean, badgePlacement: String) = HubActionResult(true, "Updated")
                override fun exportBackupJson(): String = LocalBackupSerializer.encode(
                    LocalBackupPayload(
                        schemaVersion = LocalBackupSerializer.CURRENT_SCHEMA_VERSION,
                        exportedAtUtc = "2027-01-02T00:00:00Z",
                        appVersion = "1.2.1",
                        addons = AddonsBackupSection(urls = listOf("https://a.example")),
                    ),
                )
                override fun applyBackupPayload(payload: LocalBackupPayload) = HubActionResult(true, "Restored")
            },
            startPort = 8120,
        ) ?: error("Failed to start CompanionHubServer")
        client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @After
    fun tearDown() {
        CompanionHubSearchBridge.resetForTest()
        CompanionHubPlayerBridge.resetForTest()
        server.stop()
    }

    private fun baseUrl() = "http://127.0.0.1:${server.listeningPort}"

    @Test
    fun allProtectedEndpointsRejectMissingTokenWith401() {
        val protectedGets = listOf("/api/search/status", "/api/addons", "/api/visuals", "/api/backup/export", "/api/remote/state")
        for (path in protectedGets) {
            client.newCall(Request.Builder().url("${baseUrl()}$path").get().build()).execute().use { resp ->
                assertEquals("GET $path must return 401", 401, resp.code)
            }
        }
        val protectedPosts = listOf(
            "/api/search/live", "/api/search/submit", "/api/addons/add",
            "/api/addons/toggle", "/api/addons/reorder", "/api/addons/remove",
            "/api/poster", "/api/badge", "/api/backup/preview", "/api/backup/restore",
            "/api/remote/action",
        )
        for (path in protectedPosts) {
            client.newCall(
                Request.Builder().url("${baseUrl()}$path").post("{}".toRequestBody(jsonType)).build(),
            ).execute().use { resp ->
                assertEquals("POST $path must return 401", 401, resp.code)
            }
        }
    }

    @Test
    fun pairingSearchBridge2bAndBackupAntiLeakWorkCleanly() {
        // Pair via PIN
        val pin = authStore.currentPin.value
        val token = client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/pair")
                .post("""{"pin":"$pin"}""".toRequestBody(jsonType))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.header("Set-Cookie").orEmpty().contains("HttpOnly"))
            assertTrue(resp.header("Set-Cookie").orEmpty().contains("SameSite=Strict"))
            com.google.gson.JsonParser.parseString(resp.body.string()).asJsonObject.get("token").asString
        }

        // Strict 2B: Search inactive when TV is NOT on SearchScreen
        client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/search/live")
                .header("X-Hub-Token", token)
                .post("""{"query":"interstellar","seq":1}""".toRequestBody(jsonType))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val body = resp.body.string()
            assertTrue(body.contains("\"searchActive\":false"))
            assertTrue(body.contains("\"ok\":false"))
        }

        // Register SearchScreen listener -> typing works immediately
        var receivedLive = ""
        var receivedSubmit = ""
        val listener = object : CompanionHubSearchBridge.Listener {
            override fun currentQuery() = receivedLive
            override fun onLiveQuery(query: String) { receivedLive = query }
            override fun onSubmit(query: String) { receivedSubmit = query }
        }
        CompanionHubSearchBridge.register(listener)
        client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/search/live")
                .header("X-Hub-Token", token)
                .post("""{"query":"dune ","seq":2}""".toRequestBody(jsonType))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("\"searchActive\":true"))
        }
        assertEquals("dune ", receivedLive)

        client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/search/submit")
                .header("X-Hub-Token", token)
                .post("""{"query":"dune"}""".toRequestBody(jsonType))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals("dune", receivedSubmit)

        // Backup export must contain zero tokens or credentials
        client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/backup/export")
                .header("X-Hub-Token", token)
                .get()
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            val lower = resp.body.string().lowercase()
            assertFalse(lower.contains(token.lowercase()))
            assertFalse(lower.contains("companion"))
            assertFalse(lower.contains("xtream"))
            assertFalse(lower.contains("gemini"))
            assertFalse(lower.contains("tmdb"))
        }

        // Web page stays lightweight (< 45 KB) with zero external CDN dependencies
        val html = CompanionHubWebPage.html()
        assertTrue("HTML must be < 45KB, got ${html.toByteArray().size}", html.toByteArray().size < 45_000)
        assertFalse(html.contains("https://cdn"))
        assertFalse(html.contains("googleapis.com"))
    }

    @Test
    fun remoteTabStateAndActionsWorkWithValidToken() {
        val pin = authStore.currentPin.value
        val token = client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/pair")
                .post("""{"pin":"$pin"}""".toRequestBody(jsonType))
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            com.google.gson.JsonParser.parseString(resp.body.string()).asJsonObject.get("token").asString
        }

        // Idle when no player registered
        client.newCall(
            Request.Builder().url("${baseUrl()}/api/remote/state").header("X-Hub-Token", token).get().build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body.string().contains("\"active\":false"))
        }

        val recorded = mutableListOf<Pair<String, Int?>>()
        var liveMode = false
        var delayMs = 0
        val listener = object : CompanionHubPlayerBridge.Listener {
            override fun currentState() = HubRemoteState(
                active = true,
                isLive = liveMode,
                isPlaying = true,
                title = if (liveMode) "News HD" else "Interstellar",
                subtitleDelayMs = delayMs,
                hasQuickRecall = liveMode,
            )
            override fun onAction(action: String, deltaMs: Int?): HubActionResult {
                recorded.add(action to deltaMs)
                if (action == "sub_delay_delta") {
                    delayMs = if (deltaMs == 0) 0 else delayMs + (deltaMs ?: 0)
                }
                return HubActionResult(true, "ok")
            }
        }
        CompanionHubPlayerBridge.register(listener)

        val validPayloads = listOf(
            """{"action":"play_pause"}""",
            """{"action":"seek_back_10"}""",
            """{"action":"seek_fwd_10"}""",
            """{"action":"sub_delay_delta","deltaMs":250}""",
            """{"action":"sub_delay_delta","deltaMs":-100}""",
            """{"action":"sub_delay_delta","deltaMs":"reset"}""",
            """{"action":"switch_source_auto"}""",
        )
        for (payload in validPayloads) {
            client.newCall(
                Request.Builder()
                    .url("${baseUrl()}/api/remote/action")
                    .header("X-Hub-Token", token)
                    .post(payload.toRequestBody(jsonType))
                    .build(),
            ).execute().use { resp ->
                assertEquals("Expected 200 for $payload", 200, resp.code)
            }
        }
        assertEquals(0, delayMs)

        // Invalid subtitle delay delta must be rejected with 400
        client.newCall(
            Request.Builder()
                .url("${baseUrl()}/api/remote/action")
                .header("X-Hub-Token", token)
                .post("""{"action":"sub_delay_delta","deltaMs":999}""".toRequestBody(jsonType))
                .build(),
        ).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        // Live TV actions
        liveMode = true
        for (action in listOf("iptv_prev", "iptv_next", "iptv_recall")) {
            client.newCall(
                Request.Builder()
                    .url("${baseUrl()}/api/remote/action")
                    .header("X-Hub-Token", token)
                    .post("""{"action":"$action"}""".toRequestBody(jsonType))
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
        }
        assertTrue(recorded.any { it.first == "sub_delay_delta" && it.second == 250 })
        assertTrue(recorded.any { it.first == "sub_delay_delta" && it.second == 0 })
        assertTrue(recorded.any { it.first == "iptv_prev" })
        assertTrue(recorded.any { it.first == "iptv_next" })
        assertTrue(recorded.any { it.first == "iptv_recall" })
    }

    private class SimplePrefs : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            override fun putString(key: String?, value: String?) = apply { key?.let { pending[it] = value } }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { key?.let { pending[it] = values?.toSet() } }
            override fun putInt(key: String?, value: Int) = apply { key?.let { pending[it] = value } }
            override fun putLong(key: String?, value: Long) = apply { key?.let { pending[it] = value } }
            override fun putFloat(key: String?, value: Float) = apply { key?.let { pending[it] = value } }
            override fun putBoolean(key: String?, value: Boolean) = apply { key?.let { pending[it] = value } }
            override fun remove(key: String?) = apply { key?.let { removals.add(it) } }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) -> data[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
