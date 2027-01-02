package com.nuvio.tv.core.server

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.nuvio.tv.core.iptv.XtreamAccountInfo
import com.nuvio.tv.core.iptv.XtreamCredentials
import com.nuvio.tv.core.iptv.XtreamStreamFormat
import com.nuvio.tv.core.iptv.XtreamUrlBuilder
import com.nuvio.tv.core.iptv.XtreamVerifyResult
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Secure LAN NanoHTTPD server allowing users to configure or clear an IPTV Lite
 * (Xtream Codes) account from a phone browser via QR code.
 *
 * Security guarantees:
 * - Protected by an ephemeral 128-bit random session token (constant-time check).
 * - NEVER echoes or logs username, password, or raw server URL with credentials.
 * - Strictly drains request bodies up to [MAX_BODY_BYTES] to keep HTTP keep-alive clean.
 */
class XtreamConfigServer(
    private val statusProvider: () -> XtreamStatusSnapshot,
    private val verifyAccount: (XtreamCredentials) -> XtreamVerifyResult,
    private val onAccountSaved: (XtreamCredentials, XtreamAccountInfo) -> Unit,
    private val onAccountCleared: () -> Unit,
    val sessionToken: String = generateSessionToken(),
    port: Int = DEFAULT_START_PORT,
) : NanoHTTPD(port) {
    private val gson = Gson()

    data class XtreamStatusSnapshot(
        val configured: Boolean,
        val host: String? = null,
        val preferredFormat: XtreamStreamFormat = XtreamStreamFormat.MPEG_TS,
        val accountInfo: XtreamAccountInfo? = null,
    )

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method
        return when (uri) {
            "/", "/index.html" -> {
                if (!hasValidToken(session)) {
                    return drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.FORBIDDEN,
                        mimeType = MIME_PLAINTEXT,
                        body = "Forbidden: invalid or missing session token.",
                    )
                }
                if (method == Method.GET) {
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html(sessionToken))
                } else {
                    methodNotAllowed(session)
                }
            }
            "/api/status" -> {
                if (!hasValidToken(session)) return forbiddenJson(session)
                if (method == Method.GET) {
                    val snapshot = statusProvider()
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "application/json; charset=utf-8",
                        gson.toJson(buildStatusMap(snapshot)),
                    )
                } else {
                    methodNotAllowed(session)
                }
            }
            "/api/account" -> {
                if (!hasValidToken(session)) return forbiddenJson(session)
                if (method == Method.POST) handleSaveAccount(session) else methodNotAllowed(session)
            }
            "/api/account/clear" -> {
                if (!hasValidToken(session)) return forbiddenJson(session)
                if (method == Method.POST) handleClearAccount(session) else methodNotAllowed(session)
            }
            else -> drainSmallBodyAndRespond(
                session = session,
                status = Response.Status.NOT_FOUND,
                mimeType = MIME_PLAINTEXT,
                body = "Not found",
            )
        }
    }

    private fun hasValidToken(session: IHTTPSession): Boolean {
        val provided = session.headers["x-session-token"]?.trim()
            ?: session.parms["token"]?.trim()
            ?: return false
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(StandardCharsets.UTF_8),
            sessionToken.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun handleClearAccount(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength > 0L) {
            readUtf8Body(session, contentLength.toInt())
        }
        onAccountCleared()
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(
                mapOf(
                    "status" to "cleared",
                    "configured" to false,
                    "host" to null,
                ),
            ),
        )
    }

    private fun handleSaveAccount(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse(Response.Status.BAD_REQUEST, "Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength <= 0L) {
            return errorResponse(Response.Status.BAD_REQUEST, "Payload kosong.")
        }

        val body = readUtf8Body(session, contentLength.toInt())
        val parsed = runCatching {
            val el = JsonParser.parseString(body)
            if (!el.isJsonObject) return@runCatching null
            val obj = el.asJsonObject
            val rawServerUrl = obj.get("serverUrl")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
            val username = obj.get("username")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim().orEmpty()
            val password = obj.get("password")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
            val formatRaw = obj.get("preferredFormat")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            Triple(rawServerUrl, Pair(username, password), XtreamStreamFormat.fromNameOrExtension(formatRaw))
        }.getOrNull() ?: return errorResponse(Response.Status.BAD_REQUEST, "Format JSON tidak valid.")

        val normalizedUrl = XtreamUrlBuilder.normalizeBaseUrl(parsed.first)
            ?: return errorResponse(Response.Status.BAD_REQUEST, "URL server tidak valid (contoh: http://server.com:8080).")
        val username = parsed.second.first
        val password = parsed.second.second
        if (username.isBlank() || password.isBlank()) {
            return errorResponse(Response.Status.BAD_REQUEST, "Username dan password wajib diisi.")
        }

        val credentials = XtreamCredentials(
            serverUrl = normalizedUrl,
            username = username,
            password = password,
            preferredFormat = parsed.third,
        )

        return when (val verifyResult = verifyAccount(credentials)) {
            is XtreamVerifyResult.Success -> {
                onAccountSaved(credentials, verifyResult.accountInfo)
                newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json; charset=utf-8",
                    gson.toJson(
                        mapOf(
                            "status" to "saved",
                            "configured" to true,
                            "host" to XtreamUrlBuilder.extractHost(normalizedUrl),
                            "preferredFormat" to credentials.preferredFormat.extension,
                            "accountStatus" to verifyResult.accountInfo.status,
                            "expDate" to verifyResult.accountInfo.expDate,
                            "activeCons" to verifyResult.accountInfo.activeCons,
                            "maxConnections" to verifyResult.accountInfo.maxConnections,
                        ),
                    ),
                )
            }
            is XtreamVerifyResult.Failure -> {
                val status = if (verifyResult.httpCode == 401 || verifyResult.httpCode == 403) {
                    Response.Status.UNAUTHORIZED
                } else {
                    Response.Status.BAD_REQUEST
                }
                errorResponse(status, XtreamUrlBuilder.redactForLog(verifyResult.message))
            }
        }
    }

    private fun buildStatusMap(snapshot: XtreamStatusSnapshot): Map<String, Any?> = mapOf(
        "configured" to snapshot.configured,
        "host" to snapshot.host,
        "preferredFormat" to snapshot.preferredFormat.extension,
        "accountStatus" to snapshot.accountInfo?.status,
        "expDate" to snapshot.accountInfo?.expDate,
        "activeCons" to snapshot.accountInfo?.activeCons,
        "maxConnections" to snapshot.accountInfo?.maxConnections,
    )

    private fun forbiddenJson(session: IHTTPSession): Response =
        drainSmallBodyAndRespond(
            session = session,
            status = Response.Status.FORBIDDEN,
            mimeType = "application/json; charset=utf-8",
            body = gson.toJson(mapOf("error" to "Sesi QR tidak valid atau kedaluwarsa.")),
        )

    private fun methodNotAllowed(session: IHTTPSession): Response =
        drainSmallBodyAndRespond(
            session = session,
            status = Response.Status.METHOD_NOT_ALLOWED,
            mimeType = "application/json; charset=utf-8",
            body = gson.toJson(mapOf("error" to "Method tidak diizinkan.")),
        )

    private fun drainSmallBodyAndRespond(
        session: IHTTPSession,
        status: Response.Status,
        mimeType: String,
        body: String,
    ): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        val oversized = contentLength > MAX_BODY_BYTES.toLong()
        if (contentLength > 0L && !oversized) {
            readUtf8Body(session, contentLength.toInt())
        }
        return newFixedLengthResponse(status, mimeType, body).apply {
            if (oversized) {
                addHeader("Connection", "close")
            }
        }
    }

    private fun errorResponse(
        status: Response.Status,
        message: String,
        closeConnection: Boolean = false,
    ): Response = newFixedLengthResponse(
        status,
        "application/json; charset=utf-8",
        gson.toJson(mapOf("error" to message)),
    ).apply {
        if (closeConnection) {
            addHeader("Connection", "close")
        }
    }

    private fun readUtf8Body(session: IHTTPSession, length: Int): String {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(buffer, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return String(buffer, 0, offset, StandardCharsets.UTF_8)
    }

    private fun html(token: String): String = """
<!DOCTYPE html>
<html lang="id">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>IPTV Lite (Xtream Codes) — Nuvio TV Daffa</title>
  <style>
    :root { color-scheme: dark; --bg:#0f1115; --card:#181c24; --border:#2a3140; --text:#f3f5f8; --muted:#9aa4b5; --accent:#3b82f6; --danger:#dc2626; }
    * { box-sizing: border-box; }
    body { margin:0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background:var(--bg); color:var(--text); padding:20px 16px; }
    .wrap { max-width:520px; margin:0 auto; }
    .card { background:var(--card); border:1px solid var(--border); border-radius:14px; padding:18px; }
    h1 { font-size:1.2rem; margin:0 0 6px; }
    p { color:var(--muted); font-size:0.88rem; margin:0 0 14px; line-height:1.45; }
    label { display:block; font-size:0.82rem; color:var(--muted); margin-bottom:4px; }
    .badge { display:inline-block; padding:6px 10px; border-radius:999px; font-size:0.8rem; font-weight:600; background:rgba(59,130,246,0.18); color:#bfdbfe; margin-bottom:14px; }
    input, select { width:100%; padding:11px 12px; border-radius:10px; border:1px solid var(--border); background:#12151c; color:var(--text); font-size:0.95rem; margin-bottom:12px; }
    button { width:100%; border:0; border-radius:10px; padding:12px; font-size:0.95rem; font-weight:600; color:#fff; cursor:pointer; margin-bottom:10px; }
    .save { background:var(--accent); }
    .clear { background:var(--danger); }
    .status { font-size:0.86rem; margin-top:6px; color:#bbf7d0; line-height:1.4; }
    .err { color:#fecaca; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card">
      <h1>IPTV Lite (Xtream Codes)</h1>
      <p>Khusus Live TV. Kredensial disimpan lokal di TV dan tidak pernah dikirim ke backup JSON atau log.</p>
      <div id="statusBadge" class="badge">Memuat status...</div>
      <label for="serverUrl">Server URL</label>
      <input id="serverUrl" type="url" placeholder="http://provider.example:8080" autocomplete="off" />
      <label for="username">Username</label>
      <input id="username" type="text" placeholder="Username Xtream" autocomplete="off" />
      <label for="password">Password</label>
      <input id="password" type="password" placeholder="Password Xtream" autocomplete="off" />
      <label for="format">Format Live Stream</label>
      <select id="format">
        <option value="ts" selected>MPEG-TS (.ts) — Tercepat (Disarankan)</option>
        <option value="m3u8">HLS (.m3u8)</option>
      </select>
      <button class="save" onclick="saveAccount()">Uji &amp; Simpan Akun</button>
      <button class="clear" onclick="clearAccount()">Putuskan / Hapus Akun</button>
      <div id="statusMsg" class="status"></div>
    </div>
  </div>
  <script>
    const TOKEN = '$token';
    const headers = { 'Content-Type': 'application/json', 'X-Session-Token': TOKEN };
    const badge = document.getElementById('statusBadge');
    const statusMsg = document.getElementById('statusMsg');
    async function refresh() {
      const r = await fetch('/api/status', { headers: { 'X-Session-Token': TOKEN } });
      if (!r.ok) { badge.textContent = 'Sesi tidak valid'; return; }
      const d = await r.json();
      if (d.configured) {
        const cons = (d.activeCons != null && d.maxConnections != null) ? ' · Koneksi ' + d.activeCons + '/' + d.maxConnections : '';
        badge.textContent = 'Terhubung: ' + (d.host || '') + ' (' + (d.accountStatus || 'Active') + cons + ')';
        document.getElementById('format').value = d.preferredFormat || 'ts';
      } else {
        badge.textContent = 'Belum terhubung';
      }
    }
    async function saveAccount() {
      statusMsg.className = 'status';
      statusMsg.textContent = 'Memverifikasi akun ke server...';
      const payload = {
        serverUrl: document.getElementById('serverUrl').value.trim(),
        username: document.getElementById('username').value.trim(),
        password: document.getElementById('password').value,
        preferredFormat: document.getElementById('format').value
      };
      const r = await fetch('/api/account', { method: 'POST', headers, body: JSON.stringify(payload) });
      const d = await r.json().catch(() => ({}));
      if (!r.ok) {
        statusMsg.className = 'status err';
        statusMsg.textContent = d.error || 'Gagal menyimpan akun.';
        return;
      }
      document.getElementById('password').value = '';
      const cons = (d.activeCons != null && d.maxConnections != null) ? ' | Koneksi: ' + d.activeCons + '/' + d.maxConnections : '';
      statusMsg.textContent = 'Tersimpan! Status: ' + (d.accountStatus || 'Active') + cons;
      await refresh();
    }
    async function clearAccount() {
      await fetch('/api/account/clear', { method: 'POST', headers, body: '{}' });
      document.getElementById('password').value = '';
      statusMsg.className = 'status';
      statusMsg.textContent = 'Akun IPTV Lite dihapus dari TV.';
      await refresh();
    }
    refresh();
  </script>
</body>
</html>
""".trimIndent()

    companion object {
        const val MAX_BODY_BYTES = 2048
        const val DEFAULT_START_PORT = 8830
        const val MAX_PORT_ATTEMPTS = 20

        fun generateSessionToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun startOnAvailablePort(
            statusProvider: () -> XtreamStatusSnapshot,
            verifyAccount: (XtreamCredentials) -> XtreamVerifyResult,
            onAccountSaved: (XtreamCredentials, XtreamAccountInfo) -> Unit,
            onAccountCleared: () -> Unit,
            startPort: Int = DEFAULT_START_PORT,
            maxAttempts: Int = MAX_PORT_ATTEMPTS,
        ): XtreamConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    val server = XtreamConfigServer(
                        statusProvider = statusProvider,
                        verifyAccount = verifyAccount,
                        onAccountSaved = onAccountSaved,
                        onAccountCleared = onAccountCleared,
                        port = port,
                    )
                    server.start(SOCKET_READ_TIMEOUT, false)
                    return server
                } catch (_: Exception) {
                }
            }
            return null
        }
    }
}
