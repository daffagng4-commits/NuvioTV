# Daftar Fitur & Tambahan Kustom — Nuvio TV Daffa (`1.2.0`)

Daftar fitur kustom yang telah di-porting bersih (*Clean Transplant*) dan diperkuat ke atas rilis resmi **`NuvioMedia/NuvioTV 1.2.0`**.

- **Branch aktif:** `feat/daffa-1.2.0`
- **Basis fork upstream:** `1.2.0` (`b1033f1ab`)
- **Branch cadangan stabil (beku):** `feat/audio-sync-vad` (`e1d6b8b2c`)
- **HEAD terakhir terverifikasi:** `7b5bdf3d7` + Commit 3 dokumentasi 5-kolom & matriks CI (**22 commit** non-merge sejak basis `1.2.0`)
- **Status migrasi:** **100% Selesai — Hardening, Smart Polish & Phase 2 IPTV Lite Aktif (`1.2.x`)**
- **Terakhir diperbarui:** 2027-01-02

---

## 1. Fitur Terpasang — Gelombang 1 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |
|---|---|---|---|---|
| **Branding, Updater & CI** | `Nuvio TV Daffa`, updater `1.2.x` & workflow `daffa-tv-release.yml` | **Frontend:** Nama launcher Android TV (`app_name`) & banner `In-App Updater` di `Settings → About` · **Backend:** `app/build.gradle.kts`, `values*/strings.xml`, `.github/workflows/daffa-tv-release.yml` | Mengubah `app_name` di 39 file `strings.xml` dengan `applicationId = com.nuvio.tv` tetap utuh untuk update in-place; mengaktifkan `-PsingleUniversalApk=true`, `1.2.<run>`, `versionCode = 1200 + run` | `b59d6ee73` |
| **Audio Sync (Stability)** | Guard TrueHD/MLP ARM32 (`SIGSEGV`) & `AudioSyncThreadGuard` | **Backend:** `AudioSyncFfmpegDecoder.kt`, `AudioSyncDecoder.kt`, `AudioSyncThreadGuard.kt` | Memblokir `AudioSyncFfmpegDecoder` untuk `audio/true-hd` & `audio/mlp` pada proses 32-bit ARM sehingga otomatis jatuh ke `playback tap` PCM ExoPlayer; membungkus thread background Audio Sync dengan `try/catch(Throwable)` + `UncaughtExceptionHandler` | `0bbee9c47` |
| **Metadata, Ratings & Cast** | **TVMaze 0-Key Public API** + **TMDB API Key via QR HP** | **Frontend:** `Settings → TMDB` (tombol QR atur API key pribadi), halaman Detail film/series (`Creator and Cast` & rating episode) · **Backend:** `TmdbKeyConfigServer.kt`, `TmdbUserKeyStore.kt`, repository TVMaze/IMDb | Mengisi rating episode & `Creator and Cast` beserta foto otomatis tanpa API key, tetap memprioritaskan AIOMetadata/addon, plus input TMDB API Key pribadi via QR LAN yang aman (tidak masuk log/backup) | `ec0806ac6` |
| **Skip Intro, Recap & Credits** | Fallback publik gratis **IntroDB** (`https://api.introdb.app/`, 0 API key) + transisi `Intro ↔ Recap` | **Frontend:** Tombol mengambang `Skip Intro`, `Skip Recap`, `Skip Ending`, `Skip Movie Credits` di `PlayerScreen` · **Backend:** `SkipIntroRepository.kt`, `NetworkModule.kt`, `SkipIntroVisibilityRules.kt` | Mengaktifkan tombol skip tanpa API key (tetap mempertahankan override `local.properties`), serta pemilihan deterministik `endTime` terawal untuk segmen tumpang tindih seperti *The 100 S1 E8* | `ec0806ac6` |

---

## 2. Fitur Terpasang — Gelombang 2 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |
|---|---|---|---|---|
| **Stream & Network** | Speed test bersama `fast.com` & bar per-addon **`⚡ Lancar`** | **Frontend:** `Settings → Network` (uji kecepatan) & bar tombol `⚡ Lancar` + `Uji Speed` di atas daftar sumber tiap addon pada `StreamScreen` · **Backend:** `FastComSpeedTester.kt`, `DeviceCapabilityInspector.kt`, `SmartSmoothStreamRanker.kt`, `SmoothSpeedProbe.kt` | Menyatukan mesin uji kecepatan (cache 20 menit); mengurutkan sumber per addon dari paling ringan/cocok hingga terberat tanpa menghapus stream, lengkap dengan guard fokus D-pad kiri/kanan | `2bfee7d99` |
| **Stream & Settings** | **Mode Ramah Awam (Easy Mode)** per-profil & Direct AutoPlay `1.2.0` | **Frontend:** Toggle `Mode Ramah Awam` di `Settings → Profile` & `Playback` (tanpa enum baru) · **Backend:** `EasyModeStreamRanker.kt`, `EasyModeRankedStreamsHolder.kt`, `SessionBadStreamBlacklist.kt`, `StreamScreenViewModel.kt`, `PlayerSettingsDataStore.kt` | Ranking 4-kelas 0-hardcode nama addon (`4K → 1080p → 720p`, `≤ 20 Mbps`, Safety-Net fallback, 0 ms pre-flight), guard un/install addon, dan Early-Pick 2,5 detik (`1080p/4K`) | `74e110067` |
| **Player Failover & HUD** | Failover tunggal `1.2.0`, auto-reload error pendek (`< 90s`), HUD & `ErrorOverlay` | **Frontend:** Pill `Ganti Sumber Secara Otomatis` di kanan bawah HUD player & 2-baris tombol di `ErrorOverlay` · **Backend:** `ShortPlaceholderFailoverPolicy.kt`, `StreamAutoFailoverPolicy.kt`, `PlayerRuntimeControllerStreams.kt` | Menyatukan `nextSourceFallbackCandidate` dengan `EasyModeStreamRanker` + `SessionBadStreamBlacklist`; auto-reload klip error pendek maks 4× sambil mempertahankan seluruh aksi `1.2.0` (`Play Without Audio`, `Switch to MPV`, `Report`) | `fb34d4432` |

---

## 3. Fitur Terpasang — Gelombang 3 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |
|---|---|---|---|---|
| **Subtranslate Core** | Engine Hybrid Auto-Translate (Gemini Flash + ML Kit Offline `17.0.3`) & QR API Key | **Frontend:** `Settings → Playback → Subtitles` (toggle Auto-Translate & tombol QR input Gemini API key) · **Backend:** Paket `subtranslate/*`, `TranslateKeyConfigServer.kt`, `proguard-rules.pro` | Mesin terjemahan hybrid 1-ke-1 cue (Gemini Flash + fallback ML Kit offline 30 MB), drain body keep-alive aman, 0 kebocoran key, serta menjaga Sherpa ONNX `1.2.0` tetap utuh | `8f333968a` |
| **Subtranslate Player** | Integrasi Player Main-Thread-Safe & tombol cepat **`Terjemahkan ke ID`** | **Frontend:** Tombol `Translate to ID` / `Terjemahkan ke ID` di indeks pertama rail style `SubtitleSelectionOverlay` + badge status `SubtitleTranslateBadge` · **Backend:** `PlayerRuntimeControllerSubtitleTranslate.kt`, `PlayerSidecarSubtitles.kt` | Membungkus `StyledCueTextOutput` `1.2.0` dengan `TranslatingTextOutput` & memasang Main-Thread guard (`Looper.myLooper()`) di `PlayerSidecarSubtitles.kt` agar terjemahan sidecar bebas crash | `562b99756` |
| **Subtitle Quality & AutoSync** | Filter non-dialog/kualitas, Cross-Addon Bridge EN, Sync 2-Titik/FPS & default Audio Sync | **Frontend:** Panel `SubtitleTimingDialog` (tombol preset `23.976 ↔ 25 fps`, toggle `Kalibrasi 2-Titik / Geser 1-Titik`, `Reset Timing`) · **Backend:** `SubtitleTrackHeuristics.kt`, `SubtitleQualityValidator.kt`, `AutoSyncStartupLanguageFallback.kt`, `CrossAddonReferenceBridge.kt`, `SubtitleManualSyncMath.kt`, `AudioSyncSettings.kt` | Menyaring track forced/signs/sampah saat startup, prioritas format retimable, fallback bahasa sekunder, bridge EN aditif di atas `AutoSyncProgressiveSession` `1.2.0`, dan default `AudioSyncSettings.fallbackEnabled = true` | `c479bde38` |

---

## 4. Fitur Terpasang — Gelombang 4 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |
|---|---|---|---|---|
| **Search & Player Speed** | QR Keyboard Realtime + Sesi Persisten & Tombol Speed Terpadu `0.25x–3.0x` | **Frontend:** Ikon QR di samping kanan Search Box (`SearchScreen`) + dialog status terhubung; tombol tunggal `PlaybackSpeedControlButton` di control bar utama `PlayerScreen` (ikon saat `1.0x`, berubah jadi pill mis. `1.5x`) + `SpeedSelectionDialog` scrollable · **Backend:** `PhoneSearchConfigServer.kt`, `PhoneSearchSessionRegistry.kt`, `SearchViewModel.kt`, `PlayerUiState.kt` | Ketikan HP langsung muncul di TV (`POST /api/live` + guard `seq`), sesi tetap hidup saat modal ditutup di Search & otomatis putus di `onStop()` / saat mulai video; kecepatan diperluas hingga `3.0x` (tanpa `+85s` manual) | `063d6cd88` |
| **Settings & Audio** | Backup/Restore JSON Lokal via QR LAN, Cache Cleaner 1-Klik, Preset Audio & Kalibrasi Flash-Beep | **Frontend:** `Settings → About` (baris `Backup & Restore Lokal (via HP)` & `Bersihkan Cache`); `AudioSelectionOverlay` (kartu preset suara) & `Settings → Playback → Audio` (Preset Suara & Kalibrasi A/V Flash & Beep) · **Backend:** `LocalBackup*`, `AppCacheCleaner.kt`, `AudioCalibrationAndPreset.kt`, `AudioDelayRouteDataStore.kt` | Ekspor/impor JSON aman tanpa token/API key (mencakup `easyModeEnabled`), pembersih cache tanpa menyentuh data akun/model ML Kit, preset `Normal / Clear Dialogue / Night Mode`, serta kalibrasi ±25 ms per perangkat output | `0644f0f2a` |
| **CI & Release Unlock** | Sidecar Usenet Prebuilts & Pembukaan Trigger `push:` `feat/daffa-1.2.0` | **Backend:** `.github/workflows/daffa-tv-release.yml`, `native/usenet/scripts/*` | Menambahkan verifikasi sidecar Usenet (`usenet_prebuilts_test.py`, `fetch_prebuilts.py`, `check_prebuilts.py`), daftar tes Gelombang 1–4 + `*Usenet*`, dan membuka trigger `push:` pada `feat/daffa-1.2.0` untuk rilis `v1.2.<run>` ke `daffa-latest` | `a5cf4508a` |

---

## 5. Fitur Terpasang — Hardening & Smart Polish (`1.2.x`)

| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |
|---|---|---|---|---|
| **Subtitle & Audio Sync** | Badge sumber sync (`Synced · Audio/Embedded`), Smart PGS→Teks Auto-Bridge & HUD-Aware Audio Sync Throttle | **Frontend:** Badge status di daftar subtitle `SubtitleSelectionOverlay` (`AutoSyncStatusIndicator`: `Synced · Audio` / `Synced · Embedded` & `Syncing · ...`) + toast otomatis saat beralih dari PGS · **Backend:** `AutoSyncSyncedLabel.kt`, `PgsTextTranslationBridge.kt`, `PlayerRuntimeControllerSubtitleTranslate.kt`, `AudioSyncUiThrottle.kt`, `AudioSpotSampler.kt`, `AudioSyncDecoder.kt`, `AudioSubtitleSyncController.kt` | Menampilkan sumber sync ringkas tanpa mengubah `SubtitleSyncSidePanel`; klik `Terjemahkan ke ID` saat PGS/VobSub aktif otomatis pindah ke track teks/addon terbaik (0 OCR); thread Audio Sync/ASR otomatis *yield* saat HUD/overlay TV terbuka | `6b4cfacfb` |
| **Stream Resilience & Player UX** | Demosi dub asing, Stall Watchdog `15s`, Konfirmasi `Back` 2×, Loading transparan & Guard rewind Auto-Skip | **Frontend:** Pill mengambang `Sumber macet — Ganti Sumber Secara Otomatis` (Mode Ori), toast `Tekan Back lagi untuk keluar`, toggle di `Settings → Playback → Interface`, pesan status di `LoadingOverlay` · **Backend:** `EasyModeStreamRanker.kt`, `MidPlaybackStallWatchdogPolicy.kt`, `PlayerBackExitPolicy.kt`, `SkipIntroVisibilityRules.kt`, `PlayerRuntimeControllerStreams.kt`, `PlayerRuntimeControllerMetadata.kt` | Dub asing tunggal didemosi tanpa dihapus di Mode Ramah Awam; buffering macet `≥15s` pasca frame pertama otomatis pindah (Easy Mode) atau munculkan pill (Ori Mode) dan **lanjut di timestamp terakhir**; mencegah loop skip saat rewind ke segmen yang sudah di-skip | `fb85d3f6a` |
| **Audio, Search & Backup** | Scheduled Night Mode, Search Quick-Filter Chips (`All \| Movies \| Series`) & Perluasan `LocalBackup` | **Frontend:** `Settings → Playback → Audio` (toggle + jam mulai/selesai Night Mode terjadwal); baris chip `All / Movies / Series` di atas hasil pencarian `SearchScreen` · **Backend:** `ScheduledNightModePolicy.kt`, `SearchTypeFilter.kt`, `SearchViewModel.kt`, `LocalBackupModels.kt`, `LocalBackupSerializer.kt`, `LocalBackupViewModel.kt` | Night Mode aktif otomatis pada rentang jam malam (default `22:00–06:00`) tanpa menimpa preferensi siang; filter chip murni in-memory (0 request jaringan ekstra); `LocalBackup` diperluas untuk toggle auto-translate (tanpa API key!), preset audio, jadwal Night Mode, `Back` 2×, dan opsi performa gambar/UI | `fd2e35797` |
| **Docs & CI Matrix** | Skema 5-kolom permanen `CUSTOM_FEATURES.md` & pembaruan matriks tes CI | **Backend:** `CUSTOM_FEATURES.md`, `.github/workflows/daffa-tv-release.yml` | Menstandarkan kolom `Lokasi Fitur (Frontend / Backend)` di seluruh tabel dan menambahkan semua tes baru Hardening & Polish ke CI `fullRelease` | `cfdb65a85` |

---

## 6. Fitur Terpasang — Phase 2: IPTV Lite (`1.2.x`)

| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |
|---|---|---|---|---|
| **IPTV Core & QR Server** | Mesin Xtream Codes **Live TV Only**, lazy-load LRU maks 3 kategori, store privat & server QR token | **Backend:** `XtreamModels.kt`, `XtreamUrlBuilder.kt`, `XtreamAccountStore.kt`, `XtreamFavoritesStore.kt`, `XtreamRepository.kt`, `XtreamConfigServer.kt` | Strict lazy-load per kategori dengan LRU cache maks 3 kategori (0 request & 0 cache saat belum diset); kredensial hanya di `SharedPreferences` privat (tidak masuk Favorit, `LocalBackupSerializer`, atau log via `redactForLog`); server QR dilindungi token sesi acak 128-bit & drain body keep-alive aman | `b54b88ab3` |
| **IPTV UI & Live Player** | Setup QR di `About`, tab kondisional `Live TV` (2-pane), channel zapping `CH+/CH-`, auto-reconnect & isolasi Live | **Frontend:** `Settings → About → IPTV Lite (QR Setup)` (`XtreamConfigDialog`), `Sidebar → Live TV` (`IptvLiveScreen`: 2-pane Kategori/Favorit + pencarian in-memory + daftar channel), `Player Live` (tombol Prev/Next Channel & tombol remote `CH+/CH-`) · **Backend:** `IptvLiveViewModel.kt`, `IptvLiveSessionHolder.kt`, `IptvLiveReconnectPolicy.kt`, `PlayerRuntimeControllerIptv.kt`, `Screen.kt`, `MainActivity.kt`, `NuvioNavHost.kt` | Tab `Live TV` hanya tampil saat akun terhubung (`contentType = "channel"`); auto-reconnect maks 3× (`1.5s`, `3.0s`, `5.0s`) + fallback `.m3u8 → .ts` pada percobaan ke-3; otomatis mematikan AutoSync, AudioSync/ASR, SubTranslate, SkipIntro, VOD Stall Watchdog, ShortPlaceholderFailover, dan penyimpanan progres VOD | `a492be134` |
| **Docs & CI Matrix** | Pembaruan `CUSTOM_FEATURES.md` (Section 6, 5-kolom) & matriks tes CI Phase 2 | **Backend:** `CUSTOM_FEATURES.md`, `.github/workflows/daffa-tv-release.yml` | Mendokumentasikan Phase 2 IPTV Lite pada skema 5-kolom permanen dan menambahkan `com.nuvio.tv.core.iptv.*`, `XtreamConfigServerTest`, dan `IptvLiveReconnectPolicyTest` ke `:app:testFullReleaseUnitTest` | `41d445be5` |
| **IPTV Fast-Start & QR Fix** | Pipeline Live `< 1.5s`, default `MPEG-TS (.ts)` + fallback 2-arah, dialog QR 2-kolom & redaksi log URL | **Frontend:** `Settings → About → IPTV Lite` (`XtreamConfigDialog`: layout 2-kolom `680.dp` anti-clipping) · **Backend:** `IptvLiveStartupPolicy.kt`, `IptvLiveReconnectPolicy.kt`, `XtreamModels.kt`, `XtreamAccountStore.kt`, `XtreamConfigServer.kt`, `PlayerRuntimeControllerInitialization.kt` | Bypass `probeMimeType`, `resolveClipPlaylist`, `AFR preflight`, `useLibass`, `useParallelConnections`, dan `vodCache` khusus Live; `DefaultLoadControl` latensi rendah (`4s/12s/1s/2s/back=0`); fallback `.ts ↔ .m3u8` pada retry ke-3; redaksi URL di `resolveCurrentStreamMimeType` | `22f9719fd` |
| **Video Smoothness Guard** | Default `LibassRenderMode.OVERLAY` & `DroppedFrameWatchdogPolicy` action pill | **Frontend:** Pill mengambang `Video patah — Ganti Sumber Secara Otomatis` / `Beralih ke MPV` di `PlayerScreen` (auto-dismiss `12s` / `Back`) · **Backend:** `DroppedFrameWatchdogPolicy.kt`, `PlayerRuntimeControllerStreams.kt`, `PlayerRuntimeControllerInitialization.kt`, `PlayerRuntimeControllerPlaybackEvents.kt` | Mengunci default `LibassRenderMode.OVERLAY` agar 4K MKV ASS tidak memicu `AssVideoEffectAsync` di GPU TV kelas bawah; memantau `onDroppedVideoFrames` (`≥ 18` frame / `≥ 2` laporan dalam `6s` pasca grace `3s`) lalu menawarkan pindah sumber (lanjut timestamp) atau MPV | `7b5bdf3d7` |
| **Docs & CI Matrix** | Pembaruan `CUSTOM_FEATURES.md` & matriks tes CI Fast-Start + Smoothness | **Backend:** `CUSTOM_FEATURES.md`, `.github/workflows/daffa-tv-release.yml` | Mendokumentasikan paket Fast-Start, QR 2-kolom & Smoothness Guard serta menambahkan `IptvLiveStartupPolicyTest` dan `DroppedFrameWatchdogPolicyTest` ke `:app:testFullReleaseUnitTest` | `chore(docs,ci)` |

---

## Aturan Pemeliharaan (Untuk Agent Eksekusi)

Setiap kali ada fitur baru ditambahkan, diubah, atau dihapus:
1. Perbarui bagian tabel yang sesuai di file ini (`CUSTOM_FEATURES.md`) menggunakan skema **5 kolom wajib**: `| Area | Fitur / Perbaikan | Lokasi Fitur (Frontend / Backend) | Ringkasan Cara Kerja | Commit |`.
2. Kolom **`Lokasi Fitur (Frontend / Backend)`** wajib menjelaskan lokasi nyata untuk user (nama layar, jalur Settings, overlay/panel, posisi tombol/chip/badge) atau layer backend jika murni backend.
3. Perbarui metadata `HEAD terakhir terverifikasi`, jumlah commit non-merge (`git log --oneline --no-merges 1.2.0..HEAD`), dan `Terakhir diperbarui`.
4. Cantumkan hash commit aktual hasil implementasi sebelum menutup tugas.
