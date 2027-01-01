package com.nuvio.tv.core.server

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.nuvio.tv.core.tmdb.TmdbUserKeyStore
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets

/**
 * Minimal LAN NanoHTTPD server allowing users to enter or clear their personal TMDB API key
 * from a phone browser via QR code.
 *
 * Security:
 * - `GET /api/status` NEVER returns the raw API key.
 * - `POST /api/key` validates format and NEVER echoes the raw API key back in responses or logs.
 * - Safely drains request bodies on all POST/error responses to prevent HTTP keep-alive corruption.
 */
class TmdbKeyConfigServer(
    private val isKeyConfiguredProvider: () -> Boolean,
    private val onKeySaved: (String) -> Unit,
    private val onKeyCleared: () -> Unit,
    port: Int = DEFAULT_START_PORT,
) : NanoHTTPD(port) {
    private val gson = Gson()

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method
        return when (uri) {
            "/", "/index.html" -> {
                if (method == Method.GET) {
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html())
                } else {
                    drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.METHOD_NOT_ALLOWED,
                        mimeType = "application/json; charset=utf-8",
                        body = gson.toJson(mapOf("error" to "Method tidak diizinkan.")),
                    )
                }
            }
            "/api/status" -> {
                if (method == Method.GET) {
                    val configured = isKeyConfiguredProvider()
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "application/json; charset=utf-8",
                        gson.toJson(
                            mapOf(
                                "configured" to configured,
                                "statusText" to if (configured) "Terpasang" else "Belum diset",
                            ),
                        ),
                    )
                } else {
                    drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.METHOD_NOT_ALLOWED,
                        mimeType = "application/json; charset=utf-8",
                        body = gson.toJson(mapOf("error" to "Method tidak diizinkan.")),
                    )
                }
            }
            "/api/key" -> {
                if (method == Method.POST) {
                    handleSaveKey(session)
                } else {
                    drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.METHOD_NOT_ALLOWED,
                        mimeType = "application/json; charset=utf-8",
                        body = gson.toJson(mapOf("error" to "Method tidak diizinkan.")),
                    )
                }
            }
            "/api/key/clear" -> {
                if (method == Method.POST) {
                    handleClearKey(session)
                } else {
                    drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.METHOD_NOT_ALLOWED,
                        mimeType = "application/json; charset=utf-8",
                        body = gson.toJson(mapOf("error" to "Method tidak diizinkan.")),
                    )
                }
            }
            else -> drainSmallBodyAndRespond(
                session = session,
                status = Response.Status.NOT_FOUND,
                mimeType = MIME_PLAINTEXT,
                body = "Not found",
            )
        }
    }

    private fun handleClearKey(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse("Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength > 0L) {
            readUtf8Body(session, contentLength.toInt())
        }
        onKeyCleared()
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(
                mapOf(
                    "status" to "cleared",
                    "configured" to false,
                    "statusText" to "Belum diset",
                ),
            ),
        )
    }

    private fun handleSaveKey(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse("Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength <= 0L) {
            return errorResponse("Payload kosong.")
        }
        val body = readUtf8Body(session, contentLength.toInt())
        val rawKey = runCatching {
            val element = JsonParser.parseString(body)
            if (!element.isJsonObject) return@runCatching ""
            val keyEl = element.asJsonObject.get("apiKey") ?: return@runCatching ""
            if (keyEl.isJsonPrimitive && keyEl.asJsonPrimitive.isString) keyEl.asString else ""
        }.getOrDefault("")
        val validKey = TmdbUserKeyStore.validateApiKeyFormat(rawKey)
            ?: return errorResponse("Format TMDB API Key tidak valid (16–128 karakter tanpa spasi).")

        onKeySaved(validKey)
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(
                mapOf(
                    "status" to "saved",
                    "configured" to true,
                    "statusText" to "Terpasang",
                ),
            ),
        )
    }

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

    private fun errorResponse(message: String, closeConnection: Boolean = false): Response =
        newFixedLengthResponse(
            Response.Status.BAD_REQUEST,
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

    private fun html(): String = """
<!DOCTYPE html>
<html lang="id">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>TMDB API Key — Nuvio TV Daffa</title>
  <style>
    :root { color-scheme: dark; --bg:#0f1115; --card:#181c24; --border:#2a3140; --text:#f3f5f8; --muted:#9aa4b5; --accent:#3b82f6; --danger:#dc2626; }
    * { box-sizing: border-box; }
    body { margin:0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background:var(--bg); color:var(--text); padding:20px 16px; }
    .wrap { max-width:520px; margin:0 auto; }
    .card { background:var(--card); border:1px solid var(--border); border-radius:14px; padding:18px; }
    h1 { font-size:1.25rem; margin:0 0 6px; }
    p { color:var(--muted); font-size:0.9rem; margin:0 0 14px; line-height:1.45; }
    .badge { display:inline-block; padding:6px 10px; border-radius:999px; font-size:0.82rem; font-weight:600; background:rgba(59,130,246,0.18); color:#bfdbfe; margin-bottom:14px; }
    input { width:100%; padding:12px; border-radius:10px; border:1px solid var(--border); background:#12151c; color:var(--text); font-size:0.95rem; margin-bottom:12px; }
    button { width:100%; border:0; border-radius:10px; padding:12px; font-size:0.95rem; font-weight:600; color:#fff; cursor:pointer; margin-bottom:10px; }
    .save { background:var(--accent); }
    .clear { background:var(--danger); }
    .status { font-size:0.88rem; margin-top:6px; color:#bbf7d0; }
    .err { color:#fecaca; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card">
      <h1>TMDB API Key</h1>
      <p>Tempel API Key (v3 auth) gratis dari <code>themoviedb.org/settings/api</code> untuk mengaktifkan metadata, pemeran, dan rating episode TMDB langsung di TV.</p>
      <div id="statusBadge" class="badge">Memuat status...</div>
      <input id="keyInput" type="password" placeholder="Tempel TMDB API Key di sini..." autocomplete="off" />
      <button class="save" onclick="saveKey()">Simpan API Key</button>
      <button class="clear" onclick="clearKey()">Hapus Key</button>
      <div id="statusMsg" class="status"></div>
    </div>
  </div>
  <script>
    const badge = document.getElementById('statusBadge');
    const statusMsg = document.getElementById('statusMsg');
    const keyInput = document.getElementById('keyInput');
    async function refresh() {
      const r = await fetch('/api/status');
      const d = await r.json();
      badge.textContent = 'Status: ' + d.statusText;
    }
    async function saveKey() {
      statusMsg.className = 'status';
      statusMsg.textContent = 'Menyimpan...';
      const r = await fetch('/api/key', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ apiKey: keyInput.value.trim() })
      });
      const d = await r.json().catch(() => ({}));
      if (!r.ok) {
        statusMsg.className = 'status err';
        statusMsg.textContent = d.error || 'Gagal menyimpan key.';
        return;
      }
      keyInput.value = '';
      statusMsg.textContent = 'TMDB API Key tersimpan aman di TV.';
      await refresh();
    }
    async function clearKey() {
      await fetch('/api/key/clear', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: '{}'
      });
      keyInput.value = '';
      statusMsg.className = 'status';
      statusMsg.textContent = 'TMDB API Key dihapus.';
      await refresh();
    }
    refresh();
  </script>
</body>
</html>
""".trimIndent()

    companion object {
        const val MAX_BODY_BYTES = 1024
        const val DEFAULT_START_PORT = 8096

        fun startOnAvailablePort(
            isKeyConfiguredProvider: () -> Boolean,
            onKeySaved: (String) -> Unit,
            onKeyCleared: () -> Unit,
            startPort: Int = DEFAULT_START_PORT,
            maxAttempts: Int = 10,
        ): TmdbKeyConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    val server = TmdbKeyConfigServer(
                        isKeyConfiguredProvider = isKeyConfiguredProvider,
                        onKeySaved = onKeySaved,
                        onKeyCleared = onKeyCleared,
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
