package com.nuvio.tv.core.server

import com.google.gson.Gson
import com.google.gson.JsonParser
import fi.iki.elonen.NanoHTTPD
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

private val MULTI_WHITESPACE_REGEX = Regex("\\s+")

/**
 * Normalizes and validates a final search query submitted from a phone browser.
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
 * Normalizes a live-typing query update from a phone browser.
 * Allows empty strings (so clearing the input mirrors immediately on TV), replaces control chars
 * with spaces, collapses repeated whitespace, trims leading spaces, and keeps a single trailing
 * space while typing between words. Returns `null` if null or longer than [PhoneSearchConfigServer.MAX_QUERY_LENGTH].
 */
fun sanitizePhoneSearchLiveQuery(raw: String?): String? {
    if (raw == null) return null
    val replaced = buildString(raw.length) {
        for (ch in raw) {
            append(if (ch.isISOControl()) ' ' else ch)
        }
    }
    val collapsed = replaced.replace(MULTI_WHITESPACE_REGEX, " ").trimStart()
    if (collapsed.length > PhoneSearchConfigServer.MAX_QUERY_LENGTH) {
        return null
    }
    return collapsed
}

/**
 * Minimal LAN NanoHTTPD server allowing users to type live and submit search queries from a phone
 * browser via QR code in the TV Search screen.
 *
 * Security & reliability:
 * - Zero external CDN dependencies in the inline mobile HTML/CSS/JS page.
 * - Safely drains request bodies on all POST/error responses to prevent HTTP keep-alive corruption.
 * - Sequence guard (`seq`) drops out-of-order live-typing packets so TV text never jumps backward.
 * - Never logs raw user search queries.
 */
class PhoneSearchConfigServer(
    private val onQuerySubmitted: (String) -> Unit,
    private val onQueryCleared: (() -> Unit)? = null,
    private val onLiveQueryChanged: ((String) -> Unit)? = null,
    private val onClientConnected: (() -> Unit)? = null,
    private val currentQueryProvider: (() -> String)? = null,
    port: Int = DEFAULT_START_PORT,
) : NanoHTTPD(port) {
    private val gson = Gson()
    private val lastSeq = AtomicLong(0L)

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method
        return when (uri) {
            "/", "/index.html" -> {
                if (method == Method.GET) {
                    onClientConnected?.invoke()
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html())
                } else {
                    methodNotAllowed(session)
                }
            }
            "/api/status" -> {
                if (method == Method.GET) {
                    newFixedLengthResponse(
                        Response.Status.OK,
                        "application/json; charset=utf-8",
                        gson.toJson(
                            mapOf(
                                "ok" to true,
                                "query" to currentQueryProvider?.invoke().orEmpty(),
                            ),
                        ),
                    )
                } else {
                    methodNotAllowed(session)
                }
            }
            "/api/live" -> {
                if (method == Method.POST) handleLive(session) else methodNotAllowed(session)
            }
            "/api/search" -> {
                if (method == Method.POST) handleSearch(session) else methodNotAllowed(session)
            }
            "/api/clear" -> {
                if (method == Method.POST) handleClear(session) else methodNotAllowed(session)
            }
            else -> drainSmallBodyAndRespond(
                session = session,
                status = Response.Status.NOT_FOUND,
                mimeType = MIME_PLAINTEXT,
                body = "Not found",
            )
        }
    }

    private fun handleLive(session: IHTTPSession): Response {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY_BYTES.toLong()) {
            return errorResponse("Payload terlalu besar.", closeConnection = true)
        }
        if (contentLength <= 0L) {
            return errorResponse("Payload kosong.")
        }
        val body = readUtf8Body(session, contentLength.toInt())
        val parsed = parseQueryAndSeq(body)
            ?: return errorResponse("Payload tidak valid.")
        val sanitized = sanitizePhoneSearchLiveQuery(parsed.first)
            ?: return errorResponse("Maksimal $MAX_QUERY_LENGTH karakter.")

        onClientConnected?.invoke()

        val seq = parsed.second
        if (seq > 0L) {
            while (true) {
                val current = lastSeq.get()
                if (seq <= current) {
                    return newFixedLengthResponse(
                        Response.Status.OK,
                        "application/json; charset=utf-8",
                        gson.toJson(mapOf("ok" to true, "ignored" to true)),
                    )
                }
                if (lastSeq.compareAndSet(current, seq)) break
            }
        }

        onLiveQueryChanged?.invoke(sanitized)
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(mapOf("ok" to true, "query" to sanitized)),
        )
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
        val parsed = parseQueryAndSeq(body)
        val sanitized = sanitizePhoneSearchQuery(parsed?.first)
            ?: return errorResponse("Masukkan 1–$MAX_QUERY_LENGTH karakter pencarian yang valid.")

        val seq = parsed?.second ?: 0L
        advanceSeq(seq)
        onClientConnected?.invoke()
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
        val seq = if (contentLength > 0L) {
            val body = readUtf8Body(session, contentLength.toInt())
            parseOptionalSeq(body)
        } else {
            0L
        }
        advanceSeq(seq)
        onClientConnected?.invoke()
        onQueryCleared?.invoke()
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json; charset=utf-8",
            gson.toJson(mapOf("ok" to true)),
        )
    }

    private fun advanceSeq(seq: Long) {
        if (seq > 0L) {
            lastSeq.accumulateAndGet(seq) { cur, next -> maxOf(cur, next) }
        } else {
            lastSeq.incrementAndGet()
        }
    }

    private fun parseQueryAndSeq(body: String): Pair<String, Long>? = runCatching {
        val element = JsonParser.parseString(body)
        if (!element.isJsonObject) return@runCatching null
        val obj = element.asJsonObject
        val queryEl = obj.get("query") ?: return@runCatching null
        if (!queryEl.isJsonPrimitive || !queryEl.asJsonPrimitive.isString) return@runCatching null
        val seqEl = obj.get("seq")
        val seq = if (seqEl != null && seqEl.isJsonPrimitive && seqEl.asJsonPrimitive.isNumber) {
            seqEl.asLong.coerceAtLeast(0L)
        } else {
            0L
        }
        queryEl.asString to seq
    }.getOrNull()

    private fun parseOptionalSeq(body: String): Long = runCatching {
        val element = JsonParser.parseString(body)
        if (!element.isJsonObject) return@runCatching 0L
        val seqEl = element.asJsonObject.get("seq") ?: return@runCatching 0L
        if (seqEl.isJsonPrimitive && seqEl.asJsonPrimitive.isNumber) {
            seqEl.asLong.coerceAtLeast(0L)
        } else {
            0L
        }
    }.getOrDefault(0L)

    private fun methodNotAllowed(session: IHTTPSession): Response =
        drainSmallBodyAndRespond(
            session = session,
            status = Response.Status.METHOD_NOT_ALLOWED,
            mimeType = "application/json; charset=utf-8",
            body = gson.toJson(mapOf("ok" to false, "error" to "Method tidak diizinkan.")),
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
    :root { color-scheme: dark; --bg:#0b0d12; --card:#151922; --border:#272e3d; --text:#f3f5f8; --muted:#9aa4b5; --accent:#3b82f6; --accent-hover:#2563eb; --surface:#1f2532; --ok:#22c55e; --ok-soft:#bbf7d0; --err:#ef4444; --err-soft:#fecaca; }
    * { box-sizing: border-box; }
    body { margin:0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background:var(--bg); color:var(--text); padding:20px 16px 32px; }
    .wrap { max-width:520px; margin:0 auto; }
    .card { background:var(--card); border:1px solid var(--border); border-radius:16px; padding:20px; }
    .conn { display:inline-flex; align-items:center; gap:8px; font-size:0.82rem; font-weight:600; padding:6px 12px; border-radius:999px; background:rgba(34,197,94,0.14); color:var(--ok-soft); margin-bottom:12px; }
    .conn.off { background:rgba(239,68,68,0.16); color:var(--err-soft); }
    .dot { width:8px; height:8px; border-radius:999px; background:var(--ok); flex-shrink:0; }
    .conn.off .dot { background:var(--err); }
    h1 { font-size:1.25rem; margin:0 0 6px; }
    .sub { color:var(--muted); font-size:0.9rem; margin:0 0 16px; line-height:1.45; }
    input[type="search"] { width:100%; padding:14px 12px; border-radius:12px; border:1px solid var(--border); background:#0f1219; color:var(--text); font-size:1rem; margin-bottom:12px; outline:none; }
    input[type="search"]:focus { border-color:var(--accent); }
    .actions { display:flex; gap:10px; }
    button { border:0; border-radius:12px; padding:13px 16px; font-size:0.96rem; font-weight:600; cursor:pointer; color:var(--text); }
    .primary { flex:1; background:var(--accent); color:#fff; }
    .primary:active { background:var(--accent-hover); }
    .secondary { background:var(--surface); border:1px solid var(--border); min-width:96px; }
    .status { font-size:0.9rem; min-height:1.3em; margin-top:12px; color:var(--ok-soft); }
    .status.err { color:var(--err-soft); }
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
      <div id="connBadge" class="conn">
        <span id="connDot" class="dot"></span>
        <span id="connText">Terhubung ke TV — ketikan langsung tampil</span>
      </div>
      <h1>Ketik Pencarian — Nuvio TV Daffa</h1>
      <p class="sub">Setiap huruf langsung tampil di TV. Tekan <strong>Cari</strong> untuk membuka hasil pencarian tanpa memutus koneksi.</p>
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
    const DEBOUNCE_MS = 120;
    const form = document.getElementById('searchForm');
    const input = document.getElementById('queryInput');
    const clearBtn = document.getElementById('clearBtn');
    const clearHistoryBtn = document.getElementById('clearHistoryBtn');
    const statusMsg = document.getElementById('statusMsg');
    const historyList = document.getElementById('historyList');
    const connBadge = document.getElementById('connBadge');
    const connText = document.getElementById('connText');

    let seq = 0;
    let debounceTimer = null;

    function setConnected(connected) {
      if (connected) {
        connBadge.className = 'conn';
        connText.textContent = 'Terhubung ke TV — ketikan langsung tampil';
      } else {
        connBadge.className = 'conn off';
        connText.textContent = 'Koneksi terputus — scan ulang QR di TV';
      }
    }

    function setStatus(text, isError) {
      statusMsg.className = isError ? 'status err' : 'status';
      statusMsg.textContent = text;
    }

    function cancelPendingLive() {
      if (debounceTimer !== null) {
        clearTimeout(debounceTimer);
        debounceTimer = null;
      }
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
          cancelPendingLive();
          input.value = item;
          submitQuery(item);
        });
        historyList.appendChild(btn);
      });
    }

    async function sendLive(rawValue) {
      if (rawValue.length > 120) return;
      const mySeq = ++seq;
      try {
        const res = await fetch('/api/live', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ query: rawValue, seq: mySeq })
        });
        setConnected(res.ok);
        if (!res.ok) {
          const data = await res.json().catch(() => ({}));
          if (data.error) setStatus(data.error, true);
        }
      } catch (_) {
        setConnected(false);
        setStatus('Koneksi terputus — scan ulang QR di TV.', true);
      }
    }

    async function submitQuery(raw) {
      cancelPendingLive();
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
      const mySeq = ++seq;
      setStatus('Mengirim ke TV...', false);
      try {
        const res = await fetch('/api/search', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ query: cleaned, seq: mySeq })
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok) {
          setStatus(data.error || 'Gagal mengirim ke TV.', true);
          return;
        }
        setConnected(true);
        saveHistory(cleaned);
        setStatus('Terkirim ke TV! Koneksi tetap aktif.', false);
      } catch (_) {
        setConnected(false);
        setStatus('Koneksi terputus — scan ulang QR di TV.', true);
      }
    }

    async function clearTvQuery() {
      cancelPendingLive();
      input.value = '';
      input.focus();
      const mySeq = ++seq;
      try {
        const res = await fetch('/api/clear', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ seq: mySeq })
        });
        setConnected(res.ok);
        setStatus('', false);
      } catch (_) {
        setConnected(false);
        setStatus('Koneksi terputus — scan ulang QR di TV.', true);
      }
    }

    async function syncInitialStatus() {
      try {
        const res = await fetch('/api/status');
        if (!res.ok) {
          setConnected(false);
          return;
        }
        const data = await res.json().catch(() => ({}));
        setConnected(true);
        if (!input.value && typeof data.query === 'string' && data.query.length > 0) {
          input.value = data.query;
        }
      } catch (_) {
        setConnected(false);
      }
    }

    input.addEventListener('input', () => {
      cancelPendingLive();
      if (input.value.length === 0) {
        sendLive('');
        setStatus('', false);
        return;
      }
      debounceTimer = setTimeout(() => {
        debounceTimer = null;
        sendLive(input.value);
      }, DEBOUNCE_MS);
    });

    form.addEventListener('submit', (e) => {
      e.preventDefault();
      submitQuery(input.value);
    });

    clearBtn.addEventListener('click', () => {
      clearTvQuery();
    });

    clearHistoryBtn.addEventListener('click', () => {
      try { localStorage.removeItem(STORAGE_KEY); } catch (_) {}
      renderHistory([]);
    });

    renderHistory();
    syncInitialStatus();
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
            onLiveQueryChanged: ((String) -> Unit)? = null,
            onClientConnected: (() -> Unit)? = null,
            currentQueryProvider: (() -> String)? = null,
            startPort: Int = DEFAULT_START_PORT,
            maxAttempts: Int = 10,
        ): PhoneSearchConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    val server = PhoneSearchConfigServer(
                        onQuerySubmitted = onQuerySubmitted,
                        onQueryCleared = onQueryCleared,
                        onLiveQueryChanged = onLiveQueryChanged,
                        onClientConnected = onClientConnected,
                        currentQueryProvider = currentQueryProvider,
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
