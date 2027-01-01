# Daftar Fitur & Tambahan Kustom — Nuvio TV Daffa (`1.2.0`)

Daftar fitur kustom yang telah di-porting bersih (*Clean Transplant*) ke atas rilis resmi **`NuvioMedia/NuvioTV 1.2.0`**.

- **Branch aktif:** `feat/daffa-1.2.0`
- **Basis fork upstream:** `1.2.0` (`b1033f1ab`)
- **Branch cadangan stabil (beku):** `feat/audio-sync-vad` (`e1d6b8b2c`)
- **HEAD terakhir terverifikasi:** `0bbee9c47` + commit fallback publik TVMaze/TMDB QR/IntroDB (**3 commit** non-merge sejak basis `1.2.0`)
- **Terakhir diperbarui:** 2027-01-01

---

## 1. Fitur Terpasang — Gelombang 1 (Basis `1.2.0`)

| Area | Fitur / Perbaikan | Ringkasan Cara Kerja | Commit |
|---|---|---|---|
| **Branding, Updater & CI** | `Nuvio TV Daffa`, updater `1.2.x` & workflow `daffa-tv-release.yml` (locked) | Mengubah `app_name` di 39 file `strings.xml` (EN/ID/locale + debug) dengan `applicationId = com.nuvio.tv` tetap utuh untuk update in-place; mengaktifkan `-PsingleUniversalApk=true`, `-PGITHUB_OWNER`/`-PGITHUB_REPO`, `1.2.<run>`, `versionCode = 1200 + run`; trigger CI dikunci `workflow_dispatch:` selama Gelombang 1–3 agar tidak menimpa `daffa-latest` | `b59d6ee73` |
| **Audio Sync (Stability)** | Guard TrueHD/MLP ARM32 (`SIGSEGV`) & `AudioSyncThreadGuard` | Memblokir `AudioSyncFfmpegDecoder` untuk `audio/true-hd` & `audio/mlp` pada proses 32-bit ARM sehingga otomatis jatuh ke `playback tap` PCM ExoPlayer; membungkus seluruh thread background Audio Sync (`NuvioAudioSync`, `Align`, `Fetch`, `Reference`, `AsrLoad`, `Spots`) dengan `try/catch(Throwable)` + `UncaughtExceptionHandler` | `0bbee9c47` |
| **Metadata, Ratings & Cast** | **TVMaze 0-Key Public API** + **TMDB API Key via QR HP** (`Settings → TMDB`) | Mengisi rating episode (mendukung `alignEpisodeRatings` berbasis `airdate` bawaan `1.2.0`) & `Creator and Cast` beserta foto otomatis tanpa API key, melewati panggilan mati `http://localhost/`, tetap memprioritaskan AIOMetadata/addon, plus input TMDB API Key pribadi via QR LAN yang aman (tidak masuk log/backup) | `feat(metadata,player)` |
| **Skip Intro, Recap & Credits** | Fallback publik gratis **IntroDB** (`https://api.introdb.app/`, 0 API key) + transisi `Intro ↔ Recap` | Mengaktifkan tombol `Skip Intro`, `Skip Recap`, `Skip Ending`, dan `Skip Movie Credits` tanpa API key (tetap mempertahankan cache retry `1.2.0` & override `local.properties`), serta pemilihan deterministik `endTime` terawal (tie-break `recap → opening → ending`) untuk segmen tumpang tindih seperti *The 100 S1 E8* | `feat(metadata,player)` |

---

## 2. Antrean Migrasi Gelombang 2–4

- **Gelombang 2:** Mode Ramah Awam (Easy Mode), tombol `⚡ Lancar` per addon, Auto-Failover sumber awal & reload video error pendek, tombol ganti sumber cepat.
- **Gelombang 3:** Hybrid Auto-Translate Subtitle (Gemini Flash + ML Kit offline), default Audio Sync fallback, ekstensi filter non-dialog & kualitas subtitle.
- **Gelombang 4:** QR Ketik & Cari Realtime + Sesi Persisten di Search Box, Speed Bar terpadu `0.25x–3.0x`, Backup/Restore Lokal JSON via QR HP, Cache Cleaner 1-klik, Preset Audio & Kalibrasi Flash-Beep, lalu membuka kembali trigger `push:` di `daffa-tv-release.yml` untuk rilis resmi `daffa-latest` berbasis `1.2.0`.

---

## Aturan Pemeliharaan (Untuk Agent Eksekusi)

Setiap kali ada fitur baru ditambahkan, diubah, atau dihapus:
1. Perbarui bagian tabel yang sesuai di file ini (`CUSTOM_FEATURES.md`) secara ringkas dan faktual.
2. Perbarui metadata `HEAD terakhir terverifikasi`, jumlah commit non-merge (`git log --oneline --no-merges 1.2.0..HEAD`), dan `Terakhir diperbarui`.
3. Cantumkan hash commit aktual hasil implementasi sebelum menutup tugas.
