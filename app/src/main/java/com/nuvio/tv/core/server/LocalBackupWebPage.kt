package com.nuvio.tv.core.server

/** Self-contained responsive dark web page for local JSON backup & restore over LAN. */
object LocalBackupWebPage {
    fun html(): String = """
<!DOCTYPE html>
<html lang="id">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Nuvio TV — Backup &amp; Restore Lokal</title>
  <style>
    :root {
      color-scheme: dark;
      --bg: #0f1115;
      --card: #181c24;
      --border: #2a3140;
      --text: #f3f5f8;
      --muted: #9aa4b5;
      --accent: #3b82f6;
      --accent-hover: #2563eb;
      --ok: #22c55e;
      --warn: #f59e0b;
      --err: #ef4444;
    }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif;
      background: var(--bg);
      color: var(--text);
      line-height: 1.45;
      padding: 20px 16px 40px;
    }
    .wrap { max-width: 640px; margin: 0 auto; }
    h1 { font-size: 1.35rem; margin: 0 0 6px; }
    .sub { color: var(--muted); font-size: 0.92rem; margin: 0 0 20px; }
    .card {
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: 14px;
      padding: 18px;
      margin-bottom: 16px;
    }
    .card h2 { font-size: 1.05rem; margin: 0 0 8px; }
    .note {
      background: rgba(245, 158, 11, 0.12);
      border: 1px solid rgba(245, 158, 11, 0.35);
      color: #fde68a;
      font-size: 0.85rem;
      padding: 10px 12px;
      border-radius: 10px;
      margin: 12px 0;
    }
    button {
      width: 100%;
      border: 0;
      border-radius: 10px;
      padding: 12px 16px;
      font-size: 0.96rem;
      font-weight: 600;
      cursor: pointer;
      color: #fff;
      background: var(--accent);
      transition: background 0.15s ease;
    }
    button:hover { background: var(--accent-hover); }
    button:disabled { opacity: 0.55; cursor: not-allowed; }
    input[type="file"] {
      width: 100%;
      padding: 10px;
      border: 1px dashed var(--border);
      border-radius: 10px;
      background: #12151c;
      color: var(--text);
      margin-bottom: 10px;
    }
    textarea {
      width: 100%;
      min-height: 150px;
      border: 1px solid var(--border);
      border-radius: 10px;
      background: #12151c;
      color: var(--text);
      font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
      font-size: 0.8rem;
      padding: 10px;
      margin-bottom: 10px;
      resize: vertical;
    }
    .preview {
      font-size: 0.86rem;
      color: var(--muted);
      background: #12151c;
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 10px 12px;
      margin-bottom: 12px;
      display: none;
    }
    .status {
      margin-top: 12px;
      font-size: 0.88rem;
      padding: 10px 12px;
      border-radius: 10px;
      display: none;
    }
    .status.ok { display: block; background: rgba(34, 197, 94, 0.14); color: #bbf7d0; border: 1px solid rgba(34,197,94,0.35); }
    .status.warn { display: block; background: rgba(245, 158, 11, 0.14); color: #fde68a; border: 1px solid rgba(245,158,11,0.35); }
    .status.err { display: block; background: rgba(239, 68, 68, 0.14); color: #fecaca; border: 1px solid rgba(239,68,68,0.35); }
  </style>
</head>
<body>
  <div class="wrap">
    <h1>Nuvio TV — Backup &amp; Restore Lokal</h1>
    <p class="sub">Cadangkan atau pulihkan daftar addon serta pengaturan aman melalui jaringan lokal (tanpa cloud).</p>

    <div class="card">
      <h2>1. Download Backup JSON</h2>
      <p class="sub" style="margin-bottom: 10px;">
        Berisi URL addon, pengaturan player &amp; subtitle, AutoSync/Audio Sync, serta layout/tema standar.
        Token akun &amp; API key (Trakt, SIMKL, MDBList, Debrid, Supabase) <strong>tidak pernah disertakan</strong>.
      </p>
      <div class="note">
        Perhatian: URL addon pribadi terkadang mengandung konfigurasi privat. Simpan file JSON ini secara pribadi.
      </div>
      <button type="button" onclick="window.location.href='/api/backup'">Download Backup JSON</button>
    </div>

    <div class="card">
      <h2>2. Upload &amp; Restore JSON</h2>
      <p class="sub" style="margin-bottom: 10px;">
        Pilih file JSON backup atau tempel isinya. Perubahan hanya diterapkan setelah kamu menekan <strong>Terapkan</strong> di layar TV.
      </p>
      <input id="fileInput" type="file" accept=".json,application/json" />
      <textarea id="jsonInput" placeholder="Atau tempel isi file JSON backup di sini..."></textarea>
      <div id="previewBox" class="preview"></div>
      <button id="sendBtn" type="button" onclick="sendRestore()">Kirim ke TV untuk Konfirmasi</button>
      <div id="statusBox" class="status"></div>
    </div>
  </div>

  <script>
    const fileInput = document.getElementById('fileInput');
    const jsonInput = document.getElementById('jsonInput');
    const previewBox = document.getElementById('previewBox');
    const statusBox = document.getElementById('statusBox');
    const sendBtn = document.getElementById('sendBtn');
    let pollTimer = null;

    function showStatus(cls, text) {
      statusBox.className = 'status ' + cls;
      statusBox.textContent = text;
    }

    function updatePreview() {
      const raw = jsonInput.value.trim();
      if (!raw) {
        previewBox.style.display = 'none';
        return;
      }
      try {
        const data = JSON.parse(raw);
        const sections = [];
        if (data.addons && Array.isArray(data.addons.urls)) {
          sections.push('Addons (' + data.addons.urls.length + ' URL)');
        }
        if (data.player) sections.push('Player & Subtitle');
        if (data.layoutAndTheme) sections.push('Layout & Tema');
        previewBox.style.display = 'block';
        previewBox.textContent =
          'Schema v' + (data.schemaVersion ?? '?') +
          ' • App: ' + (data.appVersion || '-') +
          ' • Bagian: ' + (sections.length ? sections.join(', ') : 'Tidak ada');
      } catch (e) {
        previewBox.style.display = 'block';
        previewBox.textContent = 'Preview gagal: format JSON belum valid.';
      }
    }

    fileInput.addEventListener('change', async (ev) => {
      const file = ev.target.files && ev.target.files[0];
      if (!file) return;
      jsonInput.value = await file.text();
      updatePreview();
    });

    jsonInput.addEventListener('input', updatePreview);

    async function sendRestore() {
      if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
      const raw = jsonInput.value.trim();
      if (!raw) {
        showStatus('err', 'Pilih file JSON backup atau tempel isinya terlebih dahulu.');
        return;
      }
      sendBtn.disabled = true;
      showStatus('warn', 'Memvalidasi dan mengirim ke TV...');
      try {
        const res = await fetch('/api/restore', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json; charset=utf-8' },
          body: raw
        });
        const data = await res.json();
        if (!res.ok) {
          showStatus('err', data.error || 'Backup ditolak oleh TV.');
          sendBtn.disabled = false;
          return;
        }
        showStatus('warn', 'Menunggu konfirmasi di layar TV...');
        pollTimer = setInterval(async () => {
          try {
            const stRes = await fetch('/api/status/' + encodeURIComponent(data.id));
            if (!stRes.ok) return;
            const st = await stRes.json();
            if (st.status === 'confirmed') {
              clearInterval(pollTimer); pollTimer = null;
              showStatus('ok', st.message || 'Restore berhasil diterapkan di TV.');
              sendBtn.disabled = false;
            } else if (st.status === 'rejected') {
              clearInterval(pollTimer); pollTimer = null;
              showStatus('err', st.message || 'Restore dibatalkan di TV.');
              sendBtn.disabled = false;
            }
          } catch (_) {}
        }, 1000);
      } catch (e) {
        showStatus('err', 'Gagal terhubung ke TV. Pastikan HP dan TV berada di Wi-Fi yang sama.');
        sendBtn.disabled = false;
      }
    }
  </script>
</body>
</html>
""".trimIndent()
}
