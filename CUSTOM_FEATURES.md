# Daftar Fitur & Tambahan Kustom — Nuvio TV Daffa (`1.2.0`)

Daftar fitur kustom yang telah di-porting bersih (*Clean Transplant*) ke atas rilis resmi **`NuvioMedia/NuvioTV 1.2.0`**.

- **Branch aktif:** `feat/daffa-1.2.0`
- **Basis fork upstream:** `1.2.0` (`b1033f1ab`)
- **Branch cadangan stabil (beku):** `feat/audio-sync-vad` (`e1d6b8b2c`)
- **HEAD terakhir terverifikasi:** `0644f0f2a` + Commit 3 finalisasi CI & rilis `1.2.x` (**12 commit** non-merge sejak basis `1.2.0`)
- **Status migrasi:** **100% Selesai — Rilis `1.2.x` Aktif**
- **Terakhir diperbarui:** 2027-01-01

---

## 1. Fitur Terpasang — Gelombang 1 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Ringkasan Cara Kerja | Commit |
|---|---|---|---|
| **Branding, Updater & CI** | `Nuvio TV Daffa`, updater `1.2.x` & workflow `daffa-tv-release.yml` (locked) | Mengubah `app_name` di 39 file `strings.xml` (EN/ID/locale + debug) dengan `applicationId = com.nuvio.tv` tetap utuh untuk update in-place; mengaktifkan `-PsingleUniversalApk=true`, `-PGITHUB_OWNER`/`-PGITHUB_REPO`, `1.2.<run>`, `versionCode = 1200 + run`; trigger CI dikunci `workflow_dispatch:` selama Gelombang 1–3 agar tidak menimpa `daffa-latest` | `b59d6ee73` |
| **Audio Sync (Stability)** | Guard TrueHD/MLP ARM32 (`SIGSEGV`) & `AudioSyncThreadGuard` | Memblokir `AudioSyncFfmpegDecoder` untuk `audio/true-hd` & `audio/mlp` pada proses 32-bit ARM sehingga otomatis jatuh ke `playback tap` PCM ExoPlayer; membungkus seluruh thread background Audio Sync (`NuvioAudioSync`, `Align`, `Fetch`, `Reference`, `AsrLoad`, `Spots`) dengan `try/catch(Throwable)` + `UncaughtExceptionHandler` | `0bbee9c47` |
| **Metadata, Ratings & Cast** | **TVMaze 0-Key Public API** + **TMDB API Key via QR HP** (`Settings → TMDB`) | Mengisi rating episode (mendukung `alignEpisodeRatings` berbasis `airdate` bawaan `1.2.0`) & `Creator and Cast` beserta foto otomatis tanpa API key, melewati panggilan mati `http://localhost/`, tetap memprioritaskan AIOMetadata/addon, plus input TMDB API Key pribadi via QR LAN yang aman (tidak masuk log/backup) | `ec0806ac6` |
| **Skip Intro, Recap & Credits** | Fallback publik gratis **IntroDB** (`https://api.introdb.app/`, 0 API key) + transisi `Intro ↔ Recap` | Mengaktifkan tombol `Skip Intro`, `Skip Recap`, `Skip Ending`, dan `Skip Movie Credits` tanpa API key (tetap mempertahankan cache retry `1.2.0` & override `local.properties`), serta pemilihan deterministik `endTime` terawal (tie-break `recap → opening → ending`) untuk segmen tumpang tindih seperti *The 100 S1 E8* | `ec0806ac6` |

---

## 2. Fitur Terpasang — Gelombang 2 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Ringkasan Cara Kerja | Commit |
|---|---|---|---|
| **Stream & Network** | Speed test bersama `fast.com` & bar per-addon **`⚡ Lancar`** | Menyatukan mesin uji kecepatan `NetworkSettingsScreen` & `SmoothSpeedProbe` ke `FastComSpeedTester` (cache 20 menit); menambah `DeviceCapabilityInspector` & `SmartSmoothStreamRanker` (0 stream dihapus, hanya diurutkan + badge rekomendasi) dengan bar `smooth_bar_$addonName` stabil & guard fokus D-pad kiri/kanan | `2bfee7d99` |
| **Stream & Settings** | **Mode Ramah Awam (Easy Mode)** per-profil & Direct AutoPlay `1.2.0` | Ranking 4-kelas 0-hardcode nama addon (`4K → 1080p → 720p`, `≤ 20 Mbps`, Safety-Net fallback, **0 ms pre-flight**, tanpa HTTP pre-flight prober), guard un/install addon (`invalidateIfAddonsChanged`, `canReuseCachedLinkForEasyMode`), Early-Pick 2,5 detik (`1080p/4K`), dan toggle 1-klik di `ProfileSettings`, `EssentialPlayback`, & `EssentialAdvanced` tanpa ubah enum `SettingsCategory`/`PlaybackSection` | `74e110067` |
| **Player Failover & HUD** | Failover tunggal `1.2.0`, auto-reload video error pendek (`< 90s`), HUD & `ErrorOverlay` | Menyatukan `nextSourceFallbackCandidate` dengan `EasyModeStreamRanker` + `SessionBadStreamBlacklist` (tanpa dua coroutine failover bentrok) & fix timeout Easy Mode `StreamScreenViewModel`; auto-reload klip error pendek (`ShortPlaceholderFailoverPolicy`, maks 4×); tombol pill `Ganti Sumber Secara Otomatis` di dekat waktu kanan bawah HUD + 2-baris `ErrorOverlay` (mempertahankan seluruh aksi `1.2.0`: `Play Without Audio`, `Switch to MPV`, `Report`) + test CI Gelombang 2 (tetap terkunci `workflow_dispatch:`) | `fb34d4432` |

---

## 3. Fitur Terpasang — Gelombang 3 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Ringkasan Cara Kerja | Commit |
|---|---|---|---|
| **Subtranslate Core** | Engine Hybrid Auto-Translate (Gemini Flash + ML Kit Offline `17.0.3`) & QR API Key | Menambah paket `subtranslate/*` (`GeminiSubtitleTranslator` exhaustive outcome, `MlKitOnDeviceTranslator` dengan progres unduh/terjemah, `HybridSubtitleTranslationCoordinator`, `EmbeddedCueGraceBuffer`, `SubtitleTranslateBadge`), `TranslateKeyConfigServer` (drain body keep-alive aman, 0 kebocoran key), UI `Settings → Subtitles`, ProGuard keep rules ML Kit (Sherpa ONNX `1.2.0` tetap utuh), dan 5 unit test | `8f333968a` |
| **Subtranslate Player** | Integrasi Player Main-Thread-Safe & tombol cepat **`Terjemahkan ke ID`** | Menambah `PlayerRuntimeControllerSubtitleTranslate.kt`, membungkus `StyledCueTextOutput` `1.2.0` dengan `TranslatingTextOutput`, memasang **Main-Thread guard** di `PlayerSidecarSubtitles.kt` (`Looper.myLooper()` check + sync `activeKey`), serta menambah tombol cepat `Translate to ID` / `Terjemahkan ke ID` di rail style `SubtitleSelectionOverlay` | `562b99756` |
| **Subtitle Quality & AutoSync** | Filter non-dialog/kualitas, Cross-Addon Bridge EN, Sync 2-Titik/FPS & default Audio Sync | Menambah `SubtitleTrackHeuristics`, `SubtitleQualityValidator` (hanya aktif saat startup auto-select), `AutoSyncStartupLanguageFallback` (prioritas format retimable & fallback bahasa sekunder), `CrossAddonReferenceBridge` (aditif di atas `AutoSyncProgressiveSession` `1.2.0`), `SubtitleManualSyncMath` + UI kalibrasi 2-titik & preset FPS (`23.976 ↔ 25 fps`) di `SubtitleTimingDialog` (MPV/libass/sidecar), mengubah default `AudioSyncSettings.fallbackEnabled` menjadi `true` (menghormati `false` user), dan menambah test CI Gelombang 3 (tetap terkunci `workflow_dispatch:`) | `c479bde38` |

---

## 4. Fitur Terpasang — Gelombang 4 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Ringkasan Cara Kerja | Commit |
|---|---|---|---|
| **Search & Player Speed** | QR Keyboard Realtime + Sesi Persisten (`SearchScreen`) & tombol Speed terpadu `0.25x–3.0x` | Menambah `PhoneSearchConfigServer` (`POST /api/live` + guard `seq`), `PhoneSearchSessionRegistry` (tetap terhubung saat modal QR ditutup di Search; otomatis putus saat `onStop()` atau mulai memutar video), memperluas `PLAYBACK_SPEEDS` hingga `3.0x` (plus `1.1x`, `1.15x`, `1.2x`, `2.25x`, `2.5x`), dan menyatukan `PlaybackSpeedControlButton` di bar utama player (hapus duplikat ikon Speed di menu `>`, tanpa `+85s` manual) | `063d6cd88` |
| **Settings & Audio** | Backup/Restore JSON Lokal via QR LAN, Cache Cleaner 1-Klik, Preset Audio & Kalibrasi Flash-Beep | Menambah `LocalBackup*` (`AboutScreen`, mencakup `easyModeEnabled`, **0 kebocoran token/API key Gemini/TMDB**), `AppCacheCleaner` 1-klik (menjaga data akun & model ML Kit tetap aman), `AudioSoundPreset` (Normal / Clear Dialogue / Night Mode) di `AudioSelectionOverlay` & Settings, serta `AvSyncCalibrationDialog` per perangkat output (`AudioDelayRouteDataStore`) tanpa menambah enum `SettingsCategory`/`PlaybackSection` | `0644f0f2a` |
| **CI & Release Unlock** | Usenet prebuilts fetch/verify & pembukaan trigger `push:` `feat/daffa-1.2.0` | Menambahkan verifikasi sidecar Usenet (`usenet_prebuilts_test.py`, `fetch_prebuilts.py`, `check_prebuilts.py`), daftar lengkap tes Gelombang 1–4 + `*Usenet*`, dan membuka trigger `push:` pada `feat/daffa-1.2.0` dengan `paths-ignore` untuk membangun & merilis `v1.2.<run>` (`versionCode = 1200 + run`) ke `daffa-latest` (`nuvio-tv-daffa.apk`) | `chore(docs,ci)` |

---

## Aturan Pemeliharaan (Untuk Agent Eksekusi)

Setiap kali ada fitur baru ditambahkan, diubah, atau dihapus:
1. Perbarui bagian tabel yang sesuai di file ini (`CUSTOM_FEATURES.md`) secara ringkas dan faktual.
2. Perbarui metadata `HEAD terakhir terverifikasi`, jumlah commit non-merge (`git log --oneline --no-merges 1.2.0..HEAD`), dan `Terakhir diperbarui`.
3. Cantumkan hash commit aktual hasil implementasi sebelum menutup tugas.
