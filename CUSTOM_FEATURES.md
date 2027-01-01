# Daftar Fitur & Tambahan Kustom — Nuvio TV Daffa

Daftar terstruktur seluruh fitur, perbaikan besar, dan tambahan kustom yang sudah masuk ke repositori ini sejak fork dari upstream `NuvioMedia/NuvioTV` (`4cb3e34` / `hotfix-1.1.1`).

- **Branch aktif:** `feat/audio-sync-vad`
- **Basis fork upstream:** `4cb3e34` (`Merge branch 'hotfix-1.1.1'`)
- **HEAD terakhir terverifikasi:** `1b8fc6e` + commit aktivasi fallback publik IntroDB untuk Skip Intro, Recap & Credits (**53 commit** non-merge sejak basis fork)
- **Terakhir diperbarui:** 2027-01-01

---

## 1. Fitur Subtitle — AutoSync, Audio Sync & Auto-Translate

| Sub-Kategori | Fitur / Tambahan | Ringkasan Cara Kerja | Commit Utama |
|---|---|---|---|
| **Audio Sync (Silero VAD v5)** | Mesin inti Silero VAD v5 & bridge ExoPlayer | Sinkronisasi subtitle langsung dari deteksi dialog suara (`PlaybackAudioTap` + `ForwardingAudioSink` + pre-warm VAD decoder) | `9f29f45`–`42c430f` |
| **Audio Sync (Default & Kompatibilitas)** | Default ON + dukung `.ass`/`.ssa` (`libass`) + filter vokal 100 Hz HPF | Otomatis aktif saat referensi sub tidak ada, mendukung subtitle anime `libass`, menyaring noise sub-bass `< 100 Hz` agar deteksi dialog lebih akurat | `3c9422c`, `626102e`, `7f1170b` |
| **Audio Sync (Diagnostik & UI TV)** | Menu Settings D-Pad + status diagnostik langsung di panel Subtitle | Menampilkan status sinkronisasi (`Ref`, `Dec`, `Audio`, error) di kartu subtitle dan menghentikan loop saat `NO_FIT` | `659f3de`, `3c9422c`, `b5e610e` |
| **AutoSync & Filter Kualitas** | Saring track non-dialog & deteksi subtitle sampah | Melewati `Signs`/`Songs`/`OP/ED`/forced yang tidak diminta, menolak sub kosong/terlalu sedikit, ranking kecocokan rilis, & prioritas format retimable | `f5b902c`, `a5e90f0`, `b192992` |
| **AutoSync (Fallback & Lanjutan)** | Fallback bahasa `id → en` + Cross-Addon EN Reference Bridge + PGS/VobSub timestamp sync | Jika sub `id` tidak cocok dengan video, mencari referensi `en` dari addon lain sebagai jembatan timing; PGS/VobSub didukung untuk sinkronisasi timestamp | `b192992`, `b420b95`, `626102e` |
| **Sinkronisasi Manual Presisi** | Kalibrasi 2-titik (*Tap-to-Sync*) & preset FPS `23.976 ↔ 25 fps` | Memperbaiki drift subtitle yang makin lama makin meleset di tengah film | `b420b95`, `8fa1c75` |
| **Hybrid Auto-Translate (ENG → ID)** | Mesin ganda **Gemini Flash** (API key via QR HP) + **Google ML Kit** (offline) | Tombol cepat **Terjemahkan ke ID** di panel subtitle, cache berbasis teks (aman walau timing di-sync ulang), indikator progres ML Kit, grace buffer `300 ms` anti-kedip teks Inggris, & fix *force close* thread sidecar | `dbc2754`–`397b964`, `5506ff7`, `bf3fa00` |
| **Fallback Error Audio Sync** | Auto-skip ke kandidat subtitle berikutnya saat `Failed` / `AudioNoSignal` | Tidak langsung menyerah pada subtitle pertama ketika decoder audio gagal | `bf3fa00` |
| **Fix Crash Native TrueHD ARM32 (`SIGSEGV`)** | Blokir `AudioSyncFfmpegDecoder` untuk `audio/true-hd` / `audio/mlp` di proses 32-bit ARM + guard `startAudioSyncThread` | Jatuh aman ke jalur `playback tap` PCM ExoPlayer tanpa crash native `ff_mlp_filter_channel_arm`, serta membungkus exception thread background Audio Sync | `b2621a4` |

---

## 2. Pemilihan Sumber & Mode Ramah Awam

| Sub-Kategori | Fitur / Tambahan | Ringkasan Cara Kerja | Commit Utama |
|---|---|---|---|
| **Mode Ramah Awam (Easy Mode)** | Toggle per-profil **Mode Ramah Awam** (*Settings → Profiles* & *Experience*) | Klik Play langsung masuk film; prioritas 4-kelas 0-hardcode nama addon (`≤ 20 Mbps`, `4K → 1080p → 720p` sesuai TV, cek hardware/DV, Early-Pick `~2,5 dtk`) | `f5b898c`, `32446c2` |
| **Safety-Net Fallback & Tanpa Pre-Flight** | Hapus `StreamPreFlightProber` (notif *"No Healthy"*) + fallback playable bitrate terendah | Langsung masuk Player ke kandidat #1 (0 ms probe HTTP); bila filter HW ketat menghasilkan 0 kandidat, otomatis jatuh ke stream playable non-CAM bitrate terendah | `813a169` |
| **Guard Lifecycle Addon** | Tahan terhadap install/uninstall/disable addon | Mengabaikan allowlist lama, validasi cache `reuseLastLink` terhadap addon aktif, syarat Early-Pick minimal `1080p` (atau `720p` di TV 720p), & invalidasi cache RAM saat daftar addon berubah | `957fbe9` |
| **Anti-Error & Failover Sumber** | Auto-Failover awal + auto-reload video error 8 detik (`< 90 dtk`) + Blacklist sesi | Otomatis pindah ke sumber cadangan (dengan urutan ranking yang sama) jika stream gagal, stuck buffering awal, atau mengirim video error pendek (`0:08`) | `1dafa57`, `7491771` |
| **Akses Cepat Ganti Sumber** | Tombol **`Ganti Sumber Secara Otomatis`** & **`Pilih Sumber Manual`** | Tersedia di **ErrorOverlay** dan sebagai **card/pill button di sebelah kiri menit** pada bar kontrol bawah Player | `f001bd9`, `7491771` |
| **Mode `⚡ Lancar` Per-Addon** | Tombol filter/ranking hardware TV & speed test per kartu addon | Mengurutkan stream paling mulus di tiap addon **tanpa menghapus** satu pun hasil scraping; terhubung ke mesin speed test bersama `fast.com` + fokus D-Pad stabil | `a7a2624`, `f8154a4` |

---

## 3. Pemutar Video (Player) & Audio

| Sub-Kategori | Fitur / Tambahan | Ringkasan Cara Kerja | Commit Utama |
|---|---|---|---|
| **Kecepatan Pemutaran** | Rentang `0.25x–3.0x` (termasuk `1.1x, 1.15x, 1.2x`) + 1 tombol terpadu permanen di bar utama | Dialog pilihan kecepatan rapi untuk scroll TV; tampil sebagai 1 tombol tunggal di bar kontrol utama (ikon Speed saat `1.0x` ↔ pill teks kecepatan saat `≠ 1.0x`, tanpa duplikat di menu `>`) | `fe793e2`, `0b95f05` |
| **Anime Chapter & Skip** | Deteksi chapter OP/ED/Preview anime otomatis | Mengenali alias chapter OP/ED/Preview/Next Episode anime untuk tombol Skip otomatis | `f91ffee` |
| **Skip Intro, Recap & Credits (IntroDB)** | Aktivasi fallback publik gratis **IntroDB** (`https://api.introdb.app/`, 0 API key) + transisi segmen tumpang tindih | Mengaktifkan tombol `Skip Intro`, `Skip Recap`, `Skip Ending`, dan `Skip Movie Credits` tanpa key (fail-silent bila API down, override via `local.properties` tetap didukung), serta aturan deterministik `endTime` terawal agar segmen `Intro ↔ Recap` tumpang tindih tampil berurutan tanpa saling menelan | `feat(player)` |
| **Audio & Kalibrasi A/V** | Preset suara 1-klik & alat kalibrasi **Flash-Beep** per perangkat | Menyetel profil suara cepat dan mengukur offset audio/video langsung di TV | `559c1c6` |

---

## 4. Pengaturan, Backup & Perawatan TV

| Sub-Kategori | Fitur / Tambahan | Ringkasan Cara Kerja | Commit Utama |
|---|---|---|---|
| **Backup & Restore Lokal** | Backup/Restore pengaturan via **Web HP (QR LAN)** format JSON | Tanpa perlu akun/token; otomatis menyertakan toggle Mode Ramah Awam & aman (anti-leak API key Gemini di JSON) | `891968e`, `32446c2` |
| **Pencarian via HP (QR LAN)** | Tombol ikon QR di Search Box + **Ketikan Realtime & Sesi Persisten** (`PhoneSearchConfigServer` + `PhoneSearchSessionRegistry`) | Koneksi tetap hidup di sesi Search (saat dialog ditutup & saat cek Detail→Back, auto-tutup pop-up saat HP tersambung, auto-stop di Home/Player/background), ketikan realtime (`POST /api/live` debounce `120 ms` + `seq` guard), indikator titik aktif di tombol QR, tombol `Putuskan`, & riwayat 8 ketikan di `localStorage` HP | `104c148`, `feat(search)` |
| **Fallback Rating Episode & Creator/Cast** | **TVMaze 0-Key Public API** + opsi **TMDB API Key via QR HP** (`Settings → TMDB`) | Mengisi rating episode & `Creator and Cast` beserta foto otomatis tanpa API key (skip URL `http://localhost/` mati, tetap prioritaskan AIOMetadata), plus input TMDB API Key pribadi via QR LAN yang aman (tidak masuk backup JSON/log) | `bdd1d8f` |
| **Cache Cleaner** | Pembersih cache **1-klik** di Settings | Menghapus cache sementara aplikasi agar penyimpanan Android TV tidak penuh | `21dd0c8` |
| **Lokalisasi (i18n)** | Sinkronisasi string Bahasa Indonesia (`values-in`) & Inggris (`values`) | Menyamakan teks untuk fitur sync, speed test, translate, cache cleaner, dan Mode Ramah Awam | `cd9ef28`, `813a169` |

---

## 5. Branding, Pembaruan (Updater) & Build CI

| Sub-Kategori | Fitur / Tambahan | Ringkasan Cara Kerja | Commit Utama |
|---|---|---|---|
| **Branding APK** | Nama aplikasi diubah menjadi **`Nuvio TV Daffa`** | Membedakan paket/nama tampil di launcher Android TV dari Nuvio ori | `a3ff9a6` |
| **Auto-Update Banner TV** | Aktivasi banner notifikasi update di Android TV | Memunculkan info pembaruan saat ada rilis baru di repo publik | `f5b902c` |
| **GitHub Actions & Rilis** | Workflow `fullRelease` universal cepat & tag rilis publik `daffa-latest` | Mempercepat build APK & mempermudah download langsung dari Android TV *(build juga sudah bisa dijalankan lokal di PC)* | `cf04fa5` |

---

## Aturan Pemeliharaan (Untuk Agent Eksekusi)

Setiap kali ada fitur baru ditambahkan, diubah, atau dihapus:
1. Perbarui bagian tabel yang sesuai di file ini (`CUSTOM_FEATURES.md`) secara ringkas dan faktual.
2. Perbarui metadata `HEAD terakhir terverifikasi`, jumlah commit non-merge (`git log --oneline --no-merges 4cb3e34..HEAD`), dan `Terakhir diperbarui`.
3. Cantumkan hash commit aktual hasil implementasi sebelum menutup tugas.
