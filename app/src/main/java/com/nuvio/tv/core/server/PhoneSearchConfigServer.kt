package com.nuvio.tv.core.server

import com.google.gson.Gson
import com.google.gson.JsonParser
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets

private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

/**
 * Normalizes and validates a search query submitted from a phone browser.
 * Replaces ISO control characters with spaces, collapses repeated whitespace, trims ends,
 * preserves Unicode titles, and returns `null` when empty or longer than [PhoneSearchConfigServer.MAX_QUERY_LENGTH].
 */
fun sanitizePhoneSearchQuery(raw: String?): String? {
    if (raw == null) return null
    val replaced = buildString(raw.length) {
        for (ch in raw) {
            append(if (ch.isISOControl()) ' ' else ch)
        }
    }
    val normalized = replaced.replace(MULTI_WHITESPACE_REGEX, " ").trim()
    if (normalized.isEmpty() || normalized.length > PhoneSearchConfigServer.MAX_QUERY_LENGTH) {
        return null
    }
    return normalized
}

/**
 * Minimal LAN NanoHTTPD server allowing users to type and submit search queries from a phone
 * browser via QR code in the TV Search screen.
 *
 * Security & reliability:
 * - Zero external CDN dependencies in the inline mobile HTML/CSS/JS page.
 * - Safely drains request bodies on all POST/error responses to prevent HTTP keep-alive corruption.
 * - Never logs raw user search queries.
 */
class PhoneSearchConfigServer(
    private val onQuerySubmitted: (String) -> Unit,
    private val onQueryCleared: (() -> Unit)? = null,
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
                        body = gson.toJson(mapOf("ok" to false, "error" to "Method tidak diizinkan.")),
                    )
                }
            }
            "/api/search" -> {
                if (method == Method.POST) {
                    handleSearch(session)
                } else {
                    drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.METHOD_NOT_ALLOWED,
                        mimeType = "application/json; charset=utf-8",
                        body = gson.toJson(mapOf("ok" to false, "error" to "Method tidak diizinkan.")),
                    )
                }
            }
            "/api/clear" -> {
                if (method == Method.POST) {
                    handleClear(session)
                } else {
                    drainSmallBodyAndRespond(
                        session = session,
                        status = Response.Status.METHOD_NOT_ALLOWED,
                        mimeType = "application/json; charset=utf-8",
                        body = gson.toJson(mapOf("ok" to false, "error" to "Method tidak diizinkan.")),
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

    private fun handleSearch(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse("Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength <= 0L) {
            return errorResponse("Query tidak boleh kosong.")
        }
        val body = readUtf8Body(session, contentLength.toInt())
        val rawQuery = runCatching {
            val element = JsonParser.parseString(body)
            if (!element.isJsonObject) return@runCatching null
            val queryElement = element.asJsonObject.get("query") ?: return@runCatching null
            if (queryElement.isJsonPrimitive && queryElement.asJsonPrimitive.isString) {
                queryElement.asString
            } else {
                null
            }
        }.getOrNull()

        val sanitized = sanitizePhoneSearchQuery(rawQuery)
            ?: return errorResponse("Masukkan 1–$MAX_QUERY_LENGTH karakter pencarian yang valid.")

        onQuerySubmitted(sanitized)
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(mapOf("ok" to true, "query" to sanitized)),
        )
    }

    private fun handleClear(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse("Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength > 0L) {
            readUtf8Body(session, contentLength.toInt())
        }
        onQueryCleared?.invoke()
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(mapOf("ok" to true)),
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
            gson.toJson(mapOf("ok" to false, "error" to message)),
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
  <title>Ketik Pencarian — Nuvio TV Daffa</title>
  <style>
    :root { color-scheme: dark; --bg:#0b0d12; --card:#151922; --border:#272e3d; --text:#f3f5f8; --muted:#9aa4b5; --accent:#3b82f6; --accent-hover:#2563eb; --surface:#1f2532; --ok:#bbf7d0; --err:#fecaca; }
    * { box-sizing: border-box; }
    body { margin:0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background:var(--bg); color:var(--text); padding:20px 16px 32px; }
    .wrap { max-width:520px; margin:0 auto; }
    .card { background:var(--card); border:1px solid var(--border); border-radius:16px; padding:20px; }
    h1 { font-size:1.25rem; margin:0 0 6px; }
    .sub { color:var(--muted); font-size:0.9rem; margin:0 0 16px; line-height:1.45; }
    input[type="search"] { width:100%; padding:14px 12px; border-radius:12px; border:1px solid var(--border); background:#0f1219; color:var(--text); font-size:1rem; margin-bottom:12px; outline:none; }
    input[type="search"]:focus { border-color:var(--accent); }
    .actions { display:flex; gap:10px; }
    button { border:0; border-radius:12px; padding:13px 16px; font-size:0.96rem; font-weight:600; cursor:pointer; color:var(--text); }
    .primary { flex:1; background:var(--accent); color:#fff; }
    .primary:active { background:var(--accent-hover); }
    .secondary { background:var(--surface); border:1px solid var(--border); min-width:96px; }
    .status { font-size:0.9rem; min-height:1.3em; margin-top:12px; color:var(--ok); }
    .status.err { color:var(--err); }
    .history { margin-top:18px; border-top:1px solid var(--border); padding-top:14px; }
    .history-head { display:flex; align-items:center; justify-content:space-between; gap:8px; margin-bottom:10px; }
    .history-title { font-size:0.86rem; font-weight:600; color:var(--muted); }
    .clear-history { background:transparent; border:1px solid var(--border); padding:6px 10px; font-size:0.78rem; color:var(--muted); border-radius:8px; }
    .chips { display:flex; flex-wrap:wrap; gap:8px; }
    .chip { background:var(--surface); border:1px solid var(--border); padding:8px 12px; border-radius:999px; font-size:0.88rem; max-width:100%; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
    .empty { color:var(--muted); font-size:0.84rem; margin:0; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card">
      <h1>Ketik Pencarian — Nuvio TV Daffa</h1>
      <p class="sub">Ketik judul film, serial, atau anime lalu tekan <strong>Cari</strong> untuk langsung menampilkan hasil di TV.</p>
      <form id="searchForm">
        <input id="queryInput" type="search" maxlength="120" autofocus autocomplete="off" enterkeyhint="search" placeholder="Ketik judul film, serial, atau anime..." />
        <div class="actions">
          <button type="submit" class="primary">Cari</button>
          <button type="button" id="clearBtn" class="secondary">Hapus</button>
        </div>
      </form>
      <div id="statusMsg" class="status" role="status" aria-live="polite"></div>
      <div class="history">
        <div class="history-head">
          <span class="history-title">Riwayat Ketikan di HP</span>
          <button type="button" id="clearHistoryBtn" class="clear-history">Bersihkan Riwayat</button>
        </div>
        <div id="historyList" class="chips"></div>
      </div>
    </div>
  </div>
  <script>
    const STORAGE_KEY = 'nuvio_tv_phone_search_history';
    const MAX_HISTORY = 8;
    const form = document.getElementById('searchForm');
    const input = document.getElementById('queryInput');
    const clearBtn = document.getElementById('clearBtn');
    const clearHistoryBtn = document.getElementById('clearHistoryBtn');
    const statusMsg = document.getElementById('statusMsg');
    const historyList = document.getElementById('historyList');

    function setStatus(text, isError) {
      statusMsg.className = isError ? 'status err' : 'status';
      statusMsg.textContent = text;
    }

    function loadHistory() {
      try {
        const raw = localStorage.getItem(STORAGE_KEY);
        const parsed = raw ? JSON.parse(raw) : [];
        return Array.isArray(parsed) ? parsed.filter((v) => typeof v === 'string' && v.trim().length > 0) : [];
      } catch (_) {
        return [];
      }
    }

    function saveHistory(query) {
      const lower = query.toLowerCase();
      const next = [query, ...loadHistory().filter((item) => item.toLowerCase() !== lower)].slice(0, MAX_HISTORY);
      try {
        localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
      } catch (_) {}
      renderHistory(next);
    }

    function renderHistory(items) {
      const list = items || loadHistory();
      while (historyList.firstChild) historyList.removeChild(historyList.firstChild);
      clearHistoryBtn.style.display = list.length > 0 ? 'inline-block' : 'none';
      if (list.length === 0) {
        const p = document.createElement('p');
        p.className = 'empty';
        p.textContent = 'Belum ada riwayat ketikan.';
        historyList.appendChild(p);
        return;
      }
      list.forEach((item) => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'chip';
        btn.textContent = item;
        btn.addEventListener('click', () => {
          input.value = item;
          submitQuery(item);
        });
        historyList.appendChild(btn);
      });
    }

    async function submitQuery(raw) {
      const cleaned = (raw || '').replace(/[\u0000-\u001F\u007F]/g, ' ').replace(/\s+/g, ' ').trim();
      if (!cleaned) {
        setStatus('Masukkan judul yang ingin dicari.', true);
        input.focus();
        return;
      }
      if (cleaned.length > 120) {
        setStatus('Maksimal 120 karakter.', true);
        return;
      }
      setStatus('Mengirim ke TV...', false);
      try {
        const res = await fetch('/api/search', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ query: cleaned })
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) {
          setStatus(data.error || 'Gagal mengirim ke TV.', true);
          return;
        }
        saveHistory(cleaned);
        setStatus('Terkirim ke TV!', false);
      } catch (_) {
        setStatus('Koneksi ke TV terputus. Coba scan ulang QR.', true);
      }
    }

    form.addEventListener('submit', (e) => {
      e.preventDefault();
      submitQuery(input.value);
    });

    clearBtn.addEventListener('click', () => {
      input.value = '';
      setStatus('', false);
      input.focus();
    });

    clearHistoryBtn.addEventListener('click', () => {
      try { localStorage.removeItem(STORAGE_KEY); } catch (_) {}
      renderHistory([]);
    });

    renderHistory();
  </script>
</body>
</html>
""".trimIndent()

    companion object {
        const val MAX_QUERY_LENGTH = 120
        const val MAX_BODY_BYTES = 2048
        const val DEFAULT_START_PORT = 8098

        fun startOnAvailablePort(
            onQuerySubmitted: (String) -> Unit,
            onQueryCleared: (() -> Unit)? = null,
            startPort: Int = DEFAULT_START_PORT,
            maxAttempts: Int = 10,
        ): PhoneSearchConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    val server = PhoneSearchConfigServer(
                        onQuerySubmitted = onQuerySubmitted,
                        onQueryCleared = onQueryCleared,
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
