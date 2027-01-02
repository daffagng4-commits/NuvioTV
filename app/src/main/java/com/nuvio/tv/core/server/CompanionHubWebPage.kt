package com.nuvio.tv.core.server

/**
 * Single-file responsive dark-mode mobile web app for Nuvio Companion Hub.
 * Zero external CDN dependencies, lightweight (< 35 KB), strictly 4 tabs:
 * 1. Search (only when TV is on Search screen)
 * 2. Addons Manager
 * 3. Custom Poster & Stream Badges
 * 4. Local Backup & Restore (JSON)
 */
object CompanionHubWebPage {
    fun manifestJson(): String = """
        {
          "name": "Nuvio Companion Hub",
          "short_name": "Nuvio Hub",
          "start_url": "/",
          "display": "standalone",
          "background_color": "#0f1115",
          "theme_color": "#0f1115"
        }
    """.trimIndent()

    fun html(): String = """
<!DOCTYPE html>
<html lang="id">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1"/>
<meta name="theme-color" content="#0f1115"/>
<meta name="apple-mobile-web-app-capable" content="yes"/>
<meta name="apple-mobile-web-app-title" content="Nuvio Hub"/>
<link rel="manifest" href="/manifest.webmanifest"/>
<title>Nuvio Companion Hub</title>
<style>
:root{color-scheme:dark;--bg:#0f1115;--card:#171b24;--line:#283042;--txt:#f3f5f8;--mut:#95a0b5;--acc:#3b82f6;--ok:#22c55e;--warn:#f59e0b;--err:#ef4444}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--txt);font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;padding:14px 12px 28px}
.wrap{max-width:560px;margin:0 auto}
.card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px;margin-bottom:12px}
h1{font-size:1.15rem;margin:0 0 4px}
h2{font-size:0.98rem;margin:0 0 8px}
p,.mut{color:var(--mut);font-size:0.84rem;margin:0 0 10px;line-height:1.4}
.row{display:flex;gap:8px;align-items:center}
.between{justify-content:space-between}
.pill{display:inline-flex;align-items:center;gap:6px;padding:4px 10px;border-radius:999px;font-size:0.78rem;font-weight:600;background:#1f2937}
.pill.ok{background:rgba(34,197,94,.16);color:#86efac}
.pill.warn{background:rgba(245,158,11,.18);color:#fde68a}
.pill.err{background:rgba(239,68,68,.18);color:#fecaca}
input,select,textarea{width:100%;padding:10px 12px;border-radius:10px;border:1px solid var(--line);background:#10141c;color:var(--txt);font-size:0.94rem}
textarea{min-height:66px;resize:vertical}
button{border:0;border-radius:10px;padding:10px 12px;font-weight:600;font-size:0.88rem;cursor:pointer;background:#242b3b;color:var(--txt)}
button.primary{background:var(--acc);color:#fff}
button.danger{background:#991b1b;color:#fff}
button.small{padding:6px 9px;font-size:0.78rem}
button:disabled{opacity:.45;cursor:not-allowed}
.tabs{display:grid;grid-template-columns:repeat(5,1fr);gap:5px;margin-bottom:12px}
.tabs button{padding:9px 2px;font-size:0.74rem;background:#161b26;border:1px solid var(--line)}
.tabs button.active{background:var(--acc);border-color:var(--acc);color:#fff}
.hide{display:none!important}
.item{border:1px solid var(--line);border-radius:10px;padding:9px 10px;margin-top:8px;background:#121620}
.item-title{font-size:0.88rem;font-weight:600;word-break:break-word}
.item-sub{font-size:0.75rem;color:var(--mut);word-break:break-all;margin-top:2px}
.msg{font-size:0.82rem;margin-top:8px;color:#bbf7d0;min-height:1.1em}
.msg.err{color:#fecaca}
.pin-input{font-size:1.6rem;letter-spacing:.5em;text-align:center;font-weight:700}
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <div class="row between">
      <div>
        <h1>Nuvio Companion Hub</h1>
        <p style="margin:0">Portal HP 1-URL · Bookmark / Add to Home Screen</p>
      </div>
      <span id="connPill" class="pill warn">Cek TV...</span>
    </div>
  </div>

  <div id="offlineBox" class="card hide">
    <p style="color:#fecaca;margin-bottom:8px">TV tidak terjangkau. Pastikan Nuvio TV Daffa terbuka dan di Wi-Fi yang sama.</p>
    <button class="primary" style="width:100%" onclick="boot()">Coba Lagi</button>
  </div>

  <div id="pairBox" class="card hide">
    <h2>Hubungkan HP ke TV</h2>
    <p>Masukkan PIN 4 digit dari <b>Settings → About → Nuvio Companion Hub</b> di TV (atau scan QR sekali).</p>
    <input id="pinInput" class="pin-input" type="tel" maxlength="4" inputmode="numeric" placeholder="••••" onkeydown="if(event.key==='Enter')pairWithPin()"/>
    <button class="primary" style="width:100%;margin-top:10px" onclick="pairWithPin()">Hubungkan</button>
    <div id="pairMsg" class="msg"></div>
  </div>

  <div id="appBox" class="hide">
    <div class="tabs">
      <button id="t-search" class="active" onclick="openTab('search')">Cari</button>
      <button id="t-addons" onclick="openTab('addons')">Addons</button>
      <button id="t-visuals" onclick="openTab('visuals')">Poster/Badge</button>
      <button id="t-backup" onclick="openTab('backup')">Backup</button>
      <button id="t-remote" onclick="openTab('remote')">Remote</button>
    </div>

    <div id="p-search" class="card">
      <div class="row between" style="margin-bottom:8px">
        <h2 style="margin:0">Keyboard Pencarian TV</h2>
        <span id="searchPill" class="pill warn">Cek status...</span>
      </div>
      <p id="searchHint">Ketikan langsung muncul di kotak Search TV jika halaman Search sedang terbuka di TV.</p>
      <input id="searchInput" type="search" maxlength="120" placeholder="Judul film, series, atau anime..." oninput="onSearchType()" onkeydown="if(event.key==='Enter')submitSearch()"/>
      <div class="row" style="margin-top:10px">
        <button class="primary" style="flex:1" onclick="submitSearch()">Cari di TV</button>
        <button onclick="clearSearch()">Hapus</button>
      </div>
      <div id="searchMsg" class="msg"></div>
    </div>

    <div id="p-addons" class="card hide">
      <h2>Addons Manager</h2>
      <div class="row">
        <input id="addonUrlInput" type="url" placeholder="https://addon.example/manifest.json"/>
        <button class="primary" onclick="addAddon()">Tambah</button>
      </div>
      <div id="addonsMsg" class="msg"></div>
      <div id="addonsList"></div>
    </div>

    <div id="p-visuals" class="card hide">
      <h2>Custom Poster (RPDB / TopPoster)</h2>
      <p>Template URL poster dengan placeholder <code>{id}</code> atau <code>{imdb}</code>.</p>
      <input id="posterInput" type="url" placeholder="https://api.ratingposterdb.com/KEY/imdb/poster-default/{id}.jpg"/>
      <div class="row" style="margin-top:8px">
        <button class="primary" style="flex:1" onclick="savePoster()">Simpan Poster</button>
        <button onclick="document.getElementById('posterInput').value='';savePoster()">Kosongkan</button>
      </div>
      <hr style="border:0;border-top:1px solid var(--line);margin:14px 0"/>
      <h2>Stream Badges</h2>
      <div class="row">
        <input id="badgeUrlInput" type="url" placeholder="https://example.com/badges.json"/>
        <button class="primary" onclick="importBadge()">Import</button>
      </div>
      <div class="row" style="margin-top:8px">
        <label class="row" style="flex:1;font-size:0.84rem"><input id="badgeFileSize" type="checkbox" style="width:auto" onchange="saveBadgeOptions()"/> Ukuran file</label>
        <select id="badgePlacement" style="width:auto" onchange="saveBadgeOptions()">
          <option value="TOP">Atas</option>
          <option value="BOTTOM">Bawah</option>
        </select>
      </div>
      <div id="visualsMsg" class="msg"></div>
      <div id="badgesList"></div>
    </div>

    <div id="p-backup" class="card hide">
      <h2>Backup &amp; Restore Lokal (JSON)</h2>
      <p>Aman tanpa token, API key, atau kredensial IPTV.</p>
      <button class="primary" style="width:100%;margin-bottom:12px" onclick="downloadBackup()">Download Backup JSON</button>
      <input id="backupFile" type="file" accept="application/json,.json" onchange="previewBackupFile()"/>
      <div id="backupPreview" class="item hide"></div>
      <button id="restoreBtn" class="primary hide" style="width:100%;margin-top:10px" onclick="confirmRestore()">Terapkan Restore ke TV</button>
      <div id="backupMsg" class="msg"></div>
    </div>

    <div id="p-remote" class="card hide">
      <div class="row between" style="margin-bottom:8px">
        <h2 style="margin:0">Remote TV &amp; Offset Subtitle</h2>
        <span id="remotePill" class="pill warn">Idle</span>
      </div>
      <div id="remoteIdle" class="item">
        <div class="item-title">Tidak ada video yang sedang diputar</div>
        <div class="item-sub">Putar film, series, atau Live TV di Nuvio TV untuk mengontrol dari sini.</div>
      </div>
      <div id="remoteActive" class="hide">
        <div class="item" style="margin-bottom:10px">
          <div id="remoteTitle" class="item-title">-</div>
          <div id="remoteMode" class="item-sub">-</div>
        </div>
        <div id="remoteVodControls">
          <div class="row" style="margin-bottom:8px">
            <button style="flex:1" onclick="sendRemote('seek_back_10')">-10 dtk</button>
            <button id="remotePlayBtn" class="primary" style="flex:1" onclick="sendRemote('play_pause')">Play/Pause</button>
            <button style="flex:1" onclick="sendRemote('seek_fwd_10')">+10 dtk</button>
          </div>
          <button style="width:100%;margin-bottom:12px" onclick="sendRemote('switch_source_auto')">Auto Ganti Sumber</button>
          <div class="item">
            <div class="row between" style="margin-bottom:8px">
              <span class="item-title">Subtitle Delay (Live)</span>
              <span id="subDelayReadout" class="pill ok">+0 ms</span>
            </div>
            <div class="row">
              <button class="small" style="flex:1" onclick="sendSubDelay(-250)">-250</button>
              <button class="small" style="flex:1" onclick="sendSubDelay(-100)">-100</button>
              <button class="small" style="flex:1" onclick="sendSubDelay(0)">Reset</button>
              <button class="small" style="flex:1" onclick="sendSubDelay(100)">+100</button>
              <button class="small" style="flex:1" onclick="sendSubDelay(250)">+250</button>
            </div>
          </div>
        </div>
        <div id="remoteLiveControls" class="hide">
          <div class="row" style="margin-bottom:8px">
            <button style="flex:1" onclick="sendRemote('iptv_prev')">Ch Prev</button>
            <button id="remoteLivePlayBtn" class="primary" style="flex:1" onclick="sendRemote('play_pause')">Play/Pause</button>
            <button style="flex:1" onclick="sendRemote('iptv_next')">Ch Next</button>
          </div>
          <button id="remoteRecallBtn" style="width:100%" onclick="sendRemote('iptv_recall')">Quick Recall (Ch Sebelumnya)</button>
        </div>
      </div>
      <div id="remoteMsg" class="msg"></div>
    </div>
  </div>
</div>

<script>
let token = localStorage.getItem('nuvio_hub_token') || '';
let seq = 0, debounceTimer = null, pendingBackupJson = '', remotePollTimer = null;
const $ = id => document.getElementById(id);

function setMsg(id, text, isErr){
  const el = $(id);
  el.textContent = text || '';
  el.className = 'msg' + (isErr ? ' err' : '');
}

async function api(path, opts={}){
  const headers = Object.assign({'Content-Type':'application/json'}, opts.headers || {});
  if (token) headers['X-Hub-Token'] = token;
  const r = await fetch(path, Object.assign({}, opts, {headers, credentials:'same-origin'}));
  if (r.status === 401 && path !== '/api/pair') {
    token = '';
    localStorage.removeItem('nuvio_hub_token');
    showPair('Sesi berakhir / dicabut dari TV. Masukkan PIN lagi.');
    throw new Error('unauthorized');
  }
  return r;
}

function showOffline(){ $('offlineBox').classList.remove('hide'); $('pairBox').classList.add('hide'); $('appBox').classList.add('hide'); $('connPill').textContent='Offline'; $('connPill').className='pill err'; }
function showPair(msg){ $('offlineBox').classList.add('hide'); $('pairBox').classList.remove('hide'); $('appBox').classList.add('hide'); $('connPill').textContent='Belum Pair'; $('connPill').className='pill warn'; if(msg) setMsg('pairMsg', msg, true); }
function showApp(){ $('offlineBox').classList.add('hide'); $('pairBox').classList.add('hide'); $('appBox').classList.remove('hide'); $('connPill').textContent='Terhubung'; $('connPill').className='pill ok'; }

async function boot(){
  try {
    const r = await fetch('/api/ping', {headers: token ? {'X-Hub-Token':token} : {}, credentials:'same-origin'});
    const d = await r.json();
    if (!d.paired) { showPair(); return; }
    showApp();
    updateSearchBadge(!!d.searchActive);
    refreshSearchStatus();
    loadAddons();
  } catch (e) { showOffline(); }
}

async function pairWithPin(){
  const pin = $('pinInput').value.trim();
  if (!/^\d{4}$/.test(pin)) { setMsg('pairMsg','Masukkan 4 angka PIN.',true); return; }
  try {
    const r = await fetch('/api/pair',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({pin})});
    const d = await r.json().catch(()=>({}));
    if (!r.ok) { setMsg('pairMsg', d.error || 'PIN ditolak.', true); return; }
    token = d.token || '';
    if (token) localStorage.setItem('nuvio_hub_token', token);
    $('pinInput').value = '';
    setMsg('pairMsg','');
    boot();
  } catch (e) { showOffline(); }
}

function openTab(name){
  ['search','addons','visuals','backup','remote'].forEach(t=>{
    $('t-'+t).className = (t===name ? 'active' : '');
    $('p-'+t).classList.toggle('hide', t!==name);
  });
  if(remotePollTimer){ clearInterval(remotePollTimer); remotePollTimer = null; }
  if(name==='search') refreshSearchStatus();
  if(name==='addons') loadAddons();
  if(name==='visuals') loadVisuals();
  if(name==='remote'){ refreshRemoteState(); remotePollTimer = setInterval(refreshRemoteState, 2000); }
}

function renderRemoteState(s){
  if(!s || !s.active){
    $('remotePill').textContent = 'Idle';
    $('remotePill').className = 'pill warn';
    $('remoteIdle').classList.remove('hide');
    $('remoteActive').classList.add('hide');
    return;
  }
  $('remoteIdle').classList.add('hide');
  $('remoteActive').classList.remove('hide');
  $('remotePill').textContent = s.isLive ? 'Live TV' : (s.isPlaying ? 'Playing' : 'Paused');
  $('remotePill').className = 'pill ' + (s.isPlaying ? 'ok' : 'warn');
  $('remoteTitle').textContent = s.title || 'Pemutar TV';
  $('remoteMode').textContent = s.isLive ? 'Mode Live TV' : 'Mode VOD / Series';
  $('remoteVodControls').classList.toggle('hide', !!s.isLive);
  $('remoteLiveControls').classList.toggle('hide', !s.isLive);
  $('remotePlayBtn').textContent = s.isPlaying ? 'Pause' : 'Play';
  $('remoteLivePlayBtn').textContent = s.isPlaying ? 'Pause' : 'Play';
  $('remoteRecallBtn').disabled = !s.hasQuickRecall;
  var d = Number(s.subtitleDelayMs || 0);
  $('subDelayReadout').textContent = (d >= 0 ? '+' : '') + d + ' ms';
}

async function refreshRemoteState(){
  try {
    const r = await api('/api/remote/state');
    const d = await r.json();
    renderRemoteState(d);
  } catch(_){}
}

async function sendRemote(action){
  try {
    const r = await api('/api/remote/action',{method:'POST',body:JSON.stringify({action:action})});
    const d = await r.json().catch(()=>({}));
    if(d.state) renderRemoteState(d.state);
    setMsg('remoteMsg', d.message || d.error || '', !r.ok);
  } catch(_){}
}

async function sendSubDelay(deltaMs){
  try {
    var payload = deltaMs === 0 ? {action:'sub_delay_delta',deltaMs:'reset'} : {action:'sub_delay_delta',deltaMs:deltaMs};
    const r = await api('/api/remote/action',{method:'POST',body:JSON.stringify(payload)});
    const d = await r.json().catch(()=>({}));
    if(d.state) renderRemoteState(d.state);
    setMsg('remoteMsg', d.message || d.error || '', !r.ok);
  } catch(_){}
}

function updateSearchBadge(active){
  $('searchPill').textContent = active ? 'TV di Search' : 'Buka Search di TV';
  $('searchPill').className = 'pill ' + (active ? 'ok' : 'warn');
}

async function refreshSearchStatus(){
  try {
    const r = await api('/api/search/status');
    const d = await r.json();
    updateSearchBadge(!!d.searchActive);
  } catch(_){}
}

function onSearchType(){
  clearTimeout(debounceTimer);
  debounceTimer = setTimeout(async ()=>{
    seq++;
    try {
      const r = await api('/api/search/live',{method:'POST',body:JSON.stringify({query:$('searchInput').value,seq})});
      const d = await r.json().catch(()=>({}));
      updateSearchBadge(!!d.searchActive);
      setMsg('searchMsg', d.message || '', !d.ok);
    } catch(_){}
  }, 120);
}

async function submitSearch(){
  try {
    const r = await api('/api/search/submit',{method:'POST',body:JSON.stringify({query:$('searchInput').value})});
    const d = await r.json().catch(()=>({}));
    updateSearchBadge(!!d.searchActive);
    setMsg('searchMsg', d.message || '', !d.ok);
  } catch(_){}
}

function clearSearch(){ $('searchInput').value=''; onSearchType(); }

async function loadAddons(){
  try {
    const r = await api('/api/addons');
    const d = await r.json();
    const list = $('addonsList');
    const items = d.addons || [];
    if(!items.length){ list.innerHTML='<p class="mut" style="margin-top:8px">Belum ada addon.</p>'; return; }
    list.innerHTML = items.map((a,i)=>{
      const enc = encodeURIComponent(a.url);
      return '<div class="item"><div class="row between"><div style="min-width:0;flex:1"><div class="item-title">' + esc(a.name||a.url) + '</div><div class="item-sub">' + esc(a.url) + '</div></div><span class="pill ' + (a.enabled?'ok':'warn') + '">' + (a.enabled?'ON':'OFF') + '</span></div><div class="row" style="margin-top:8px"><button class="small" onclick="toggleAddon(\'' + enc + '\',' + (!a.enabled) + ')">' + (a.enabled?'Matikan':'Aktifkan') + '</button><button class="small" ' + (i===0?'disabled':'') + ' onclick="moveAddon(' + i + ',-1)">↑</button><button class="small" ' + (i===items.length-1?'disabled':'') + ' onclick="moveAddon(' + i + ',1)">↓</button><button class="small danger" onclick="removeAddon(\'' + enc + '\')">Hapus</button></div></div>';
    }).join('');
    window._hubAddons = items;
  } catch(_){}
}

async function addAddon(){
  const url = $('addonUrlInput').value.trim();
  if(!url) return;
  const r = await api('/api/addons/add',{method:'POST',body:JSON.stringify({url})});
  const d = await r.json().catch(()=>({}));
  setMsg('addonsMsg', d.message || d.error || '', !r.ok);
  if(r.ok){ $('addonUrlInput').value=''; loadAddons(); }
}

async function toggleAddon(enc, enabled){
  const r = await api('/api/addons/toggle',{method:'POST',body:JSON.stringify({url:decodeURIComponent(enc),enabled})});
  const d = await r.json().catch(()=>({}));
  setMsg('addonsMsg', d.message || d.error || '', !r.ok);
  loadAddons();
}

async function moveAddon(idx, delta){
  const urls = (window._hubAddons||[]).map(x=>x.url);
  const to = idx + delta;
  if(to<0||to>=urls.length) return;
  [urls[idx],urls[to]]=[urls[to],urls[idx]];
  const r = await api('/api/addons/reorder',{method:'POST',body:JSON.stringify({urls})});
  const d = await r.json().catch(()=>({}));
  setMsg('addonsMsg', d.message || d.error || '', !r.ok);
  loadAddons();
}

async function removeAddon(enc){
  const r = await api('/api/addons/remove',{method:'POST',body:JSON.stringify({url:decodeURIComponent(enc)})});
  const d = await r.json().catch(()=>({}));
  setMsg('addonsMsg', d.message || d.error || '', !r.ok);
  loadAddons();
}

async function loadVisuals(){
  try {
    const r = await api('/api/visuals');
    const d = await r.json();
    $('posterInput').value = d.customPosterPattern || '';
    $('badgeFileSize').checked = !!d.showFileSizeBadges;
    $('badgePlacement').value = d.badgePlacement || 'BOTTOM';
    const imports = d.badgeImports || [];
    const list = $('badgesList');
    if(!imports.length){ list.innerHTML='<p class="mut" style="margin-top:8px">Belum ada stream badge diimpor.</p>'; return; }
    list.innerHTML = imports.map(b=>{
      const enc = encodeURIComponent(b.sourceUrl);
      return '<div class="item"><div class="row between"><div style="min-width:0;flex:1"><div class="item-title">' + esc(b.name||b.sourceUrl) + '</div><div class="item-sub">' + esc(b.sourceUrl) + '</div></div>' + (b.active?'<span class="pill ok">Aktif</span>':'') + '</div><div class="row" style="margin-top:8px"><button class="small" onclick="badgeAct(\'active\',\'' + enc + '\')">Aktifkan</button><button class="small danger" onclick="badgeAct(\'delete\',\'' + enc + '\')">Hapus</button></div></div>';
    }).join('');
  } catch(_){}
}

async function savePoster(){
  const r = await api('/api/poster',{method:'POST',body:JSON.stringify({pattern:$('posterInput').value.trim()})});
  const d = await r.json().catch(()=>({}));
  setMsg('visualsMsg', d.message || d.error || '', !r.ok);
}

async function importBadge(){
  const r = await api('/api/badge',{method:'POST',body:JSON.stringify({action:'import',sourceUrl:$('badgeUrlInput').value.trim()})});
  const d = await r.json().catch(()=>({}));
  setMsg('visualsMsg', d.message || d.error || '', !r.ok);
  if(r.ok){ $('badgeUrlInput').value=''; loadVisuals(); }
}

async function badgeAct(action, enc){
  const r = await api('/api/badge',{method:'POST',body:JSON.stringify({action,sourceUrl:decodeURIComponent(enc)})});
  const d = await r.json().catch(()=>({}));
  setMsg('visualsMsg', d.message || d.error || '', !r.ok);
  loadVisuals();
}

async function saveBadgeOptions(){
  const r = await api('/api/badge',{method:'POST',body:JSON.stringify({action:'options',showFileSizeBadges:$('badgeFileSize').checked,badgePlacement:$('badgePlacement').value})});
  const d = await r.json().catch(()=>({}));
  setMsg('visualsMsg', d.message || d.error || '', !r.ok);
}

async function downloadBackup(){
  try {
    const r = await api('/api/backup/export',{method:'GET'});
    const blob = await r.blob();
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = 'nuvio-tv-daffa-backup.json';
    a.click();
    setMsg('backupMsg','Backup JSON berhasil diunduh.');
  } catch(_){}
}

async function previewBackupFile(){
  const f = $('backupFile').files[0];
  if(!f) return;
  pendingBackupJson = await f.text();
  const r = await api('/api/backup/preview',{method:'POST',body:pendingBackupJson});
  const d = await r.json().catch(()=>({}));
  if(!r.ok){ setMsg('backupMsg', d.error || 'File backup tidak valid.', true); $('backupPreview').classList.add('hide'); $('restoreBtn').classList.add('hide'); return; }
  $('backupPreview').innerHTML = '<div class="item-title">Ringkasan Backup</div><div class="item-sub">Addon: ' + d.addonCount + ' · Player: ' + (d.hasPlayerSection?'Ya':'Tidak') + ' · Layout/Tema: ' + (d.hasLayoutThemeSection?'Ya':'Tidak') + '</div>';
  $('backupPreview').classList.remove('hide');
  $('restoreBtn').classList.remove('hide');
  setMsg('backupMsg','Siap diterapkan.');
}

async function confirmRestore(){
  if(!pendingBackupJson) return;
  const r = await api('/api/backup/restore',{method:'POST',body:pendingBackupJson});
  const d = await r.json().catch(()=>({}));
  setMsg('backupMsg', d.message || d.error || '', !r.ok);
  if(r.ok){ $('restoreBtn').classList.add('hide'); }
}

function esc(s){ return String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c])); }
boot();
</script>
</body>
</html>
""".trimIndent()
}
