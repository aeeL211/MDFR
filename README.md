# MDFR

Pengunduh langsung untuk tautan [ModsFire](https://modsfire.com), dibuat seringan mungkin untuk Android. Tidak ada layar, tidak ada kolom URL, tidak ada iklan.

[![Build APK](https://github.com/aeeL211/MDFR/actions/workflows/build.yml/badge.svg)](https://github.com/aeeL211/MDFR/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/aeeL211/MDFR?label=rilis)](https://github.com/aeeL211/MDFR/releases/latest)
[![License](https://img.shields.io/github/license/aeeL211/MDFR)](LICENSE)

## Fitur

- **Tanpa UI** — kirim tautan, unduhan langsung dimulai. Progres ada di notifikasi Android.
- **Tautan bebas** — tidak ada URL yang dikunci. Semua tautan `modsfire.com` bisa dipakai.
- **Layanan unduhan sendiri** — progres dan validasi ukuran file terkendali, tanpa macet di status “Dijeda” seperti `DownloadManager` di sebagian perangkat.
- **Nama file otomatis unik** — `file.zip`, `file (1).zip`, `file (2).zip`, dan seterusnya.
- **Tersimpan di folder Download** — publik dan mudah ditemukan.
- **Tanpa AndroidX, tanpa library pihak ketiga** — hanya API platform.
- **APK ±40 KB** — R8 + resource shrinking.
- **Android 6.0+** (minSdk 23), target Android 16 (API 36).

## Unduh

Ambil APK terbaru dari [Releases](https://github.com/aeeL211/MDFR/releases/latest), atau langsung: **[MDFR.apk](https://github.com/aeeL211/MDFR/releases/latest/download/MDFR.apk)**.

Bisa juga buka tab **Actions** dan unduh artifact `MDFR.apk` dari build terakhir.

> APK rilis ditandatangani dengan keystore tetap dari repository secrets, jadi versi baru bisa langsung memperbarui versi lama tanpa uninstall (lihat bagian [Signing](#signing)).

## Cara pakai

Pilih salah satu:

1. **Bagikan tautan** — di browser atau aplikasi ModsFire, tekan **Share** lalu pilih **MDFR**.
2. **Buka dengan MDFR** — tekan tautan `modsfire.com/...`, lalu pilih **MDFR** saat Android menanyakan aplikasi pembuka.
3. **Salin tautan** — salin tautan ModsFire ke clipboard, lalu buka ikon **MDFR**.

Unduhan langsung dimulai dan muncul di notifikasi. File masuk ke folder **Download**. Kalau nama sudah ada, MDFR menyimpannya sebagai `nama (1).ext`, `nama (2).ext`, dan seterusnya. Notifikasi selesai bisa diketuk untuk langsung membuka file.

Tidak ada tautan bawaan yang perlu diubah: aplikasi selalu memakai tautan yang sedang dikirim atau ada di clipboard.

## Build

Prasyarat:

- JDK 21
- Android SDK Platform 36
- Gradle wrapper sudah disertakan (Gradle 9.6.0)

```bash
./gradlew :app:assembleRelease
```

APK ada di:

```text
app/build/outputs/apk/release/app-release.apk
```

Build debug:

```bash
./gradlew :app:assembleDebug
```

### Signing

Rilis CI ditandatangani dengan keystore tetap dari repository secrets (`MDFR_KEYSTORE_B64`, `MDFR_KEYSTORE_PASSWORD`, `MDFR_KEY_ALIAS`, `MDFR_KEY_PASSWORD`), sehingga rilis berikutnya bisa memperbarui versi lama tanpa uninstall. Tanpa secrets tersebut, build memakai debug signing config supaya APK tetap bisa dipasang langsung.

Untuk build lokal dengan keystore sendiri:

```bash
export MDFR_KEYSTORE_PATH=/path/keystore.jks
export MDFR_KEYSTORE_PASSWORD=...
export MDFR_KEY_ALIAS=...
export MDFR_KEY_PASSWORD=...
./gradlew :app:assembleRelease
```

## CI

Workflow [`.github/workflows/build.yml`](.github/workflows/build.yml) berjalan pada setiap push ke `main`, pull request, dan tag `v*`.

- JDK Temurin 21
- Gradle cache
- `assembleRelease` dengan R8 dan resource shrinking
- Artifact APK mentah (tanpa zip ulang)
- Tag `v*` otomatis membuat GitHub Release

## Cara kerja

Aplikasi tidak menampilkan layar. Saat menerima tautan, ia membuka halaman file ModsFire di `WebView` transparan berukuran 1×1 piksel untuk mendapatkan cookie sesi, lalu **langsung** membuka `https://modsfire.com/d/{id}`. Halaman itu mengalihkan ke CDN, dan URL R2 bertanda tangan yang tertangkap diserahkan ke `DownloadService`.

Tidak ada tombol yang ditekan lewat JavaScript, jadi alur ini tidak rusak kalau ModsFire mengubah tombol **Generate Link** atau **Download**. `WebView` memakai User-Agent aslinya: penanda `; wv` dan `Version/4.0` diperlukan agar Cloudflare tidak menampilkan tantangan **“Just a moment…”**. Kalau verifikasi tetap muncul, layar `WebView` ditampilkan otomatis setelah 10 detik agar bisa diselesaikan.

`DownloadService` adalah layanan latar depan kecil yang mengalirkan file langsung ke folder `Download/` lewat MediaStore (Android 10+) atau file publik (Android 9 ke bawah). Ukuran hasil unduhan dicocokkan dengan `Content-Length`; kalau terputus, file parsial dihapus dan notifikasi menampilkan alasannya. Ini menghindari file rusak yang tidak bisa dibuka.

## Struktur

```text
app/src/main/java/aeeL/MDFR/
├── MainActivity.java       # aktivitas transparan: intent, WebView, izin
├── ModsfireResolver.java   # normalisasi tautan + parsing nama file
├── DownloadService.java    # layanan latar depan: unduh, progres, validasi
├── DownloadNames.java      # nama unik + tipe MIME
├── MediaStoreDest.java     # tujuan MediaStore (API 29+)
├── LegacyDest.java         # tujuan file publik (API 23–28)
└── MediaStoreNames.java    # cek duplikat via MediaStore (API 29+)
```

## Izin

- `INTERNET` — membuka halaman ModsFire dan mengunduh.
- `WRITE_EXTERNAL_STORAGE` (hanya sampai API 28) — menulis ke folder Download publik di Android lama.
- `FOREGROUND_SERVICE` dan `FOREGROUND_SERVICE_DATA_SYNC` — menjaga unduhan tetap berjalan saat aplikasi ditutup.
- `POST_NOTIFICATIONS` (Android 13+) — menampilkan progres unduhan. Kalau ditolak, unduhan tetap berjalan.

Android 10 ke atas tidak memerlukan izin penyimpanan karena file ditulis ke koleksi Downloads lewat MediaStore.

## Lisensi

[MIT](LICENSE) © 2026 aeeL
