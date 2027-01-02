package com.nuvio.tv.core.server

import com.google.gson.Gson
import com.google.gson.JsonParser
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets

data class HubAddonItem(
    val url: String,
    val name: String,
    val enabled: Boolean,
)

data class HubBadgeImportItem(
    val sourceUrl: String,
    val name: String,
    val active: Boolean,
)

data class HubVisualsSnapshot(
    val customPosterPattern: String = "",
    val showFileSizeBadges: Boolean = true,
    val badgePlacement: String = "BOTTOM",
    val badgeImports: List<HubBadgeImportItem> = emptyList(),
)

data class HubActionResult(
    val ok: Boolean,
    val message: String,
)

interface CompanionHubCallbacks {
    fun getAddons(): List<HubAddonItem>
    fun addAddon(url: String): HubActionResult
    fun toggleAddon(url: String, enabled: Boolean): HubActionResult
    fun reorderAddons(urls: List<String>): HubActionResult
    fun removeAddon(url: String): HubActionResult

    fun getVisuals(): HubVisualsSnapshot
    fun savePosterPattern(pattern: String): HubActionResult
    fun importBadge(sourceUrl: String, payload: String): HubActionResult
    fun setActiveBadge(sourceUrl: String): HubActionResult
    fun deleteBadge(sourceUrl: String): HubActionResult
    fun updateBadgeOptions(showFileSizeBadges: Boolean, badgePlacement: String): HubActionResult

    fun exportBackupJson(): String
    fun applyBackupPayload(payload: LocalBackupPayload): HubActionResult
}

/**
 * Unified foreground-only Companion Hub server (port [DEFAULT_START_PORT]).
 *
 * Strictly exposes 4 tabs:
 * 1. Search (Option 2B: active ONLY when TV is already on SearchScreen)
 * 2. Addons Manager
 * 3. Custom Poster & Stream Badges
 * 4. Local Backup & Restore (JSON)
 *
 * NEVER exposes IPTV credentials, Gemini API keys, or TMDB API keys.
 */
class CompanionHubServer(
    private val authStore: CompanionHubAuthStore,
    private val callbacks: CompanionHubCallbacks,
    port: Int = DEFAULT_START_PORT,
) : NanoHTTPD(port) {
    private val gson = Gson()

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method
        return when (uri) {
            "/", "/index.html" -> {
                if (method == Method.GET) {
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", CompanionHubWebPage.html())
                } else methodNotAllowed(session)
            }
            "/manifest.webmanifest" -> {
                if (method == Method.GET) {
                    newFixedLengthResponse(Response.Status.OK, "application/manifest+json; charset=utf-8", CompanionHubWebPage.manifestJson())
                } else methodNotAllowed(session)
            }
            "/pair" -> {
                if (method == Method.GET) handleQrPair(session) else methodNotAllowed(session)
            }
            "/api/pair" -> {
                if (method == Method.POST) handlePinPair(session) else methodNotAllowed(session)
            }
            "/api/ping" -> {
                if (method == Method.GET) {
                    jsonResponse(
                        Response.Status.OK,
                        mapOf(
                            "online" to true,
                            "paired" to isAuthorized(session),
                            "searchActive" to CompanionHubSearchBridge.isSearchActive(),
                        ),
                    )
                } else methodNotAllowed(session)
            }
            "/api/search/status" -> requireAuth(session) {
                if (method == Method.GET) {
                    jsonResponse(
                        Response.Status.OK,
                        mapOf(
                            "searchActive" to CompanionHubSearchBridge.isSearchActive(),
                            "query" to CompanionHubSearchBridge.currentQuery(),
                        ),
                    )
                } else methodNotAllowed(session)
            }
            "/api/search/live" -> requireAuth(session) {
                if (method == Method.POST) handleSearchLive(session) else methodNotAllowed(session)
            }
            "/api/search/submit" -> requireAuth(session) {
                if (method == Method.POST) handleSearchSubmit(session) else methodNotAllowed(session)
            }
            "/api/addons" -> requireAuth(session) {
                if (method == Method.GET) {
                    jsonResponse(Response.Status.OK, mapOf("addons" to callbacks.getAddons()))
                } else methodNotAllowed(session)
            }
            "/api/addons/add" -> requireAuth(session) {
                if (method == Method.POST) handleAddonAdd(session) else methodNotAllowed(session)
            }
            "/api/addons/toggle" -> requireAuth(session) {
                if (method == Method.POST) handleAddonToggle(session) else methodNotAllowed(session)
            }
            "/api/addons/reorder" -> requireAuth(session) {
                if (method == Method.POST) handleAddonReorder(session) else methodNotAllowed(session)
            }
            "/api/addons/remove" -> requireAuth(session) {
                if (method == Method.POST) handleAddonRemove(session) else methodNotAllowed(session)
            }
            "/api/visuals" -> requireAuth(session) {
                if (method == Method.GET) {
                    jsonResponse(Response.Status.OK, callbacks.getVisuals())
                } else methodNotAllowed(session)
            }
            "/api/poster" -> requireAuth(session) {
                if (method == Method.POST) handlePosterSave(session) else methodNotAllowed(session)
            }
            "/api/badge" -> requireAuth(session) {
                if (method == Method.POST) handleBadgeAction(session) else methodNotAllowed(session)
            }
            "/api/backup/export" -> requireAuth(session) {
                if (method == Method.GET) {
                    val json = callbacks.exportBackupJson()
                    newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json).apply {
                        addHeader("Content-Disposition", "attachment; filename=\"nuvio-tv-daffa-backup.json\"")
                        addHeader("Cache-Control", "no-store")
                    }
                } else methodNotAllowed(session)
            }
            "/api/backup/preview" -> requireAuth(session) {
                if (method == Method.POST) handleBackupPreview(session) else methodNotAllowed(session)
            }
            "/api/backup/restore" -> requireAuth(session) {
                if (method == Method.POST) handleBackupRestore(session) else methodNotAllowed(session)
            }
            "/api/remote/state" -> requireAuth(session) {
                if (method == Method.GET) {
                    jsonResponse(Response.Status.OK, CompanionHubPlayerBridge.currentState())
                } else methodNotAllowed(session)
            }
            "/api/remote/action" -> requireAuth(session) {
                if (method == Method.POST) handleRemoteAction(session) else methodNotAllowed(session)
            }
            else -> drainAndRespond(session, Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }
    }

    private fun handleQrPair(session: IHTTPSession): Response {
        val code = session.parameters["code"]?.firstOrNull()
        val token = authStore.pairWithQrCode(code)
            ?: return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Invalid or expired QR pairing code.")
        val html = """
            <!DOCTYPE html><html><head><meta charset="utf-8"/><title>Paired</title></head>
            <body style="background:#0f1115;color:#fff;font-family:system-ui;padding:24px">
            <script>try{localStorage.setItem('nuvio_hub_token','$token');}catch(_){}location.replace('/');</script>
            <p>Pairing berhasil. Mengalihkan...</p></body></html>
        """.trimIndent()
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
            addHeader("Set-Cookie", buildAuthCookie(token))
            addHeader("Cache-Control", "no-store")
        }
    }

    private fun handlePinPair(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val pin = runCatching {
            JsonParser.parseString(body).asJsonObject.get("pin")?.asString
        }.getOrNull()
        return when (val result = authStore.pairWithPin(pin)) {
            is PinPairResult.Success -> jsonResponse(
                Response.Status.OK,
                mapOf("status" to "paired", "token" to result.deviceToken),
            ).apply {
                addHeader("Set-Cookie", buildAuthCookie(result.deviceToken))
                addHeader("Cache-Control", "no-store")
            }
            is PinPairResult.InvalidPin -> jsonResponse(
                Response.Status.UNAUTHORIZED,
                mapOf("error" to "PIN salah. Sisa percobaan: ${result.remainingAttempts}."),
            )
            is PinPairResult.RateLimited -> jsonResponse(
                Response.Status.TOO_MANY_REQUESTS,
                mapOf(
                    "error" to "Terlalu banyak percobaan salah. Coba lagi dalam ${result.retryAfterSeconds} detik.",
                    "retryAfterSeconds" to result.retryAfterSeconds,
                ),
            )
        }
    }

    private fun handleSearchLive(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val parsed = runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            val q = obj.get("query")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val seq = obj.get("seq")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
            q to seq
        }.getOrNull() ?: return jsonError(Response.Status.BAD_REQUEST, "JSON tidak valid.")
        val result = CompanionHubSearchBridge.dispatchLiveQuery(parsed.first, parsed.second)
        return jsonResponse(
            Response.Status.OK,
            mapOf("ok" to result.ok, "searchActive" to result.searchActive, "message" to result.message),
        )
    }

    private fun handleSearchSubmit(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val q = runCatching {
            JsonParser.parseString(body).asJsonObject.get("query")?.takeIf { it.isJsonPrimitive }?.asString
        }.getOrNull()
        val result = CompanionHubSearchBridge.dispatchSubmit(q)
        return jsonResponse(
            Response.Status.OK,
            mapOf("ok" to result.ok, "searchActive" to result.searchActive, "message" to result.message),
        )
    }

    private fun handleAddonAdd(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val url = runCatching { JsonParser.parseString(body).asJsonObject.get("url")?.asString.orEmpty() }.getOrDefault("")
        return toActionResponse(callbacks.addAddon(url))
    }

    private fun handleAddonToggle(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val parsed = runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            obj.get("url").asString to obj.get("enabled").asBoolean
        }.getOrNull() ?: return jsonError(Response.Status.BAD_REQUEST, "JSON tidak valid.")
        return toActionResponse(callbacks.toggleAddon(parsed.first, parsed.second))
    }

    private fun handleAddonReorder(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val urls = runCatching {
            JsonParser.parseString(body).asJsonObject.getAsJsonArray("urls").map { it.asString }
        }.getOrNull() ?: return jsonError(Response.Status.BAD_REQUEST, "JSON tidak valid.")
        return toActionResponse(callbacks.reorderAddons(urls))
    }

    private fun handleAddonRemove(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val url = runCatching { JsonParser.parseString(body).asJsonObject.get("url")?.asString.orEmpty() }.getOrDefault("")
        return toActionResponse(callbacks.removeAddon(url))
    }

    private fun handlePosterSave(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val pattern = runCatching { JsonParser.parseString(body).asJsonObject.get("pattern")?.asString.orEmpty() }.getOrDefault("")
        return toActionResponse(callbacks.savePosterPattern(pattern))
    }

    private fun handleBadgeAction(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
            ?: return jsonError(Response.Status.BAD_REQUEST, "JSON tidak valid.")
        val action = obj.get("action")?.asString.orEmpty()
        val result = when (action) {
            "import" -> callbacks.importBadge(
                sourceUrl = obj.get("sourceUrl")?.asString.orEmpty(),
                payload = obj.get("payload")?.asString.orEmpty(),
            )
            "active" -> callbacks.setActiveBadge(obj.get("sourceUrl")?.asString.orEmpty())
            "delete" -> callbacks.deleteBadge(obj.get("sourceUrl")?.asString.orEmpty())
            "options" -> callbacks.updateBadgeOptions(
                showFileSizeBadges = obj.get("showFileSizeBadges")?.asBoolean ?: true,
                badgePlacement = obj.get("badgePlacement")?.asString.orEmpty(),
            )
            else -> return jsonError(Response.Status.BAD_REQUEST, "Aksi badge tidak dikenali.")
        }
        return toActionResponse(result)
    }

    private fun handleBackupPreview(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        return when (val parsed = LocalBackupSerializer.parseAndValidate(body)) {
            is LocalBackupValidationResult.Valid -> jsonResponse(
                Response.Status.OK,
                mapOf(
                    "valid" to true,
                    "addonCount" to parsed.summary.addonCount,
                    "hasAddonsSection" to parsed.summary.hasAddonsSection,
                    "hasPlayerSection" to parsed.summary.hasPlayerSection,
                    "hasLayoutThemeSection" to parsed.summary.hasLayoutThemeSection,
                    "exportedAtUtc" to parsed.summary.exportedAtUtc,
                ),
            )
            is LocalBackupValidationResult.Invalid -> jsonError(Response.Status.BAD_REQUEST, parsed.message)
        }
    }

    private fun handleBackupRestore(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        return when (val parsed = LocalBackupSerializer.parseAndValidate(body)) {
            is LocalBackupValidationResult.Valid -> toActionResponse(callbacks.applyBackupPayload(parsed.payload))
            is LocalBackupValidationResult.Invalid -> jsonError(Response.Status.BAD_REQUEST, parsed.message)
        }
    }

    private fun handleRemoteAction(session: IHTTPSession): Response {
        val body = readBodySafely(session, MAX_SMALL_BODY_BYTES)
            ?: return jsonError(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
            ?: return jsonError(Response.Status.BAD_REQUEST, "JSON tidak valid.")
        val action = obj.get("action")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        val deltaEl = obj.get("deltaMs")
        val resetFlag = obj.get("reset")?.takeIf { it.isJsonPrimitive }?.let {
            runCatching { it.asBoolean }.getOrDefault(false)
        } ?: false
        val deltaMs = when {
            resetFlag -> 0
            deltaEl == null || deltaEl.isJsonNull -> null
            deltaEl.isJsonPrimitive && deltaEl.asJsonPrimitive.isNumber -> runCatching { deltaEl.asInt }.getOrNull()
            deltaEl.isJsonPrimitive && deltaEl.asString.equals("reset", ignoreCase = true) -> 0
            else -> return jsonError(Response.Status.BAD_REQUEST, "Nilai deltaMs tidak valid.")
        }
        val result = CompanionHubPlayerBridge.dispatchAction(action, deltaMs)
        val state = CompanionHubPlayerBridge.currentState()
        return jsonResponse(
            status = if (result.ok) Response.Status.OK else Response.Status.BAD_REQUEST,
            body = if (result.ok) {
                mapOf("ok" to true, "message" to result.message, "state" to state)
            } else {
                mapOf("ok" to false, "error" to result.message, "state" to state)
            },
        )
    }

    private inline fun requireAuth(session: IHTTPSession, block: () -> Response): Response {
        if (!isAuthorized(session)) {
            return drainAndRespond(
                session = session,
                status = Response.Status.UNAUTHORIZED,
                mimeType = "application/json; charset=utf-8",
                body = gson.toJson(mapOf("error" to "Unauthorized: pairing required.")),
            )
        }
        return block()
    }

    private fun isAuthorized(session: IHTTPSession): Boolean {
        val headerToken = session.headers["x-hub-token"]?.trim()
        if (authStore.isValidDeviceToken(headerToken)) return true
        val cookieToken = extractCookieValue(session.headers["cookie"], AUTH_COOKIE_NAME)
        return authStore.isValidDeviceToken(cookieToken)
    }

    private fun extractCookieValue(cookieHeader: String?, name: String): String? {
        if (cookieHeader.isNullOrBlank()) return null
        return cookieHeader.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')
            ?.trim()
    }

    private fun buildAuthCookie(token: String): String =
        "$AUTH_COOKIE_NAME=$token; HttpOnly; SameSite=Strict; Path=/; Max-Age=31536000"

    private fun toActionResponse(result: HubActionResult): Response = jsonResponse(
        status = if (result.ok) Response.Status.OK else Response.Status.BAD_REQUEST,
        body = if (result.ok) mapOf("ok" to true, "message" to result.message) else mapOf("ok" to false, "error" to result.message),
    )

    private fun jsonResponse(status: Response.Status, body: Any): Response =
        newFixedLengthResponse(status, "application/json; charset=utf-8", gson.toJson(body))

    private fun jsonError(status: Response.Status, message: String, closeConnection: Boolean = false): Response =
        jsonResponse(status, mapOf("error" to message)).apply {
            if (closeConnection) addHeader("Connection", "close")
        }

    private fun methodNotAllowed(session: IHTTPSession): Response =
        drainAndRespond(session, Response.Status.METHOD_NOT_ALLOWED, "application/json; charset=utf-8", gson.toJson(mapOf("error" to "Method not allowed.")))

    private fun drainAndRespond(session: IHTTPSession, status: Response.Status, mimeType: String, body: String): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        val oversized = contentLength > MAX_BODY_BYTES.toLong()
        if (contentLength > 0L && !oversized) {
            readBodyBytes(session, contentLength.toInt())
        }
        return newFixedLengthResponse(status, mimeType, body).apply {
            if (oversized) addHeader("Connection", "close")
        }
    }

    private fun readBodySafely(session: IHTTPSession, maxBytes: Int): String? {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > maxBytes.toLong()) return null
        if (contentLength <= 0L) return ""
        return readBodyBytes(session, contentLength.toInt())
    }

    private fun readBodyBytes(session: IHTTPSession, length: Int): String {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(buffer, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return String(buffer, 0, offset, StandardCharsets.UTF_8)
    }

    companion object {
        const val DEFAULT_START_PORT = 8099
        const val MAX_PORT_ATTEMPTS = 7 // 8099..8105
        const val MAX_SMALL_BODY_BYTES = 16 * 1024
        const val MAX_BODY_BYTES = 256 * 1024
        const val AUTH_COOKIE_NAME = "nuvio_hub_token"

        fun startOnAvailablePort(
            authStore: CompanionHubAuthStore,
            callbacks: CompanionHubCallbacks,
            startPort: Int = DEFAULT_START_PORT,
            maxAttempts: Int = MAX_PORT_ATTEMPTS,
        ): CompanionHubServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    val server = CompanionHubServer(authStore = authStore, callbacks = callbacks, port = port)
                    server.start(SOCKET_READ_TIMEOUT, false)
                    return server
                } catch (_: Exception) {
                }
            }
            return null
        }
    }
}
