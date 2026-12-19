# Muse Multidesk — Android

Multi-account Muse launcher for phones. Same idea as the desktop app: one window,
many accounts, each with its own `hatch_sess` cookie.

## What it does

- One WebView, one account at a time. Switching an account snapshots the cookie
  jar and localStorage into `SharedPreferences` and restores the target account's
  snapshot before the page loads. Only one renderer ever exists, so ten accounts
  cost the same memory as one.
- Dark launcher UI: top bar with the active account chip and a reload button,
  thumb-reachable bottom navigation (**Akun / Notif / Grup / Unduh / Muat**), and
  full-screen rounded-card panels for accounts, notifications, group chat and
  the download center.
- Every page, popup and sign-in/connector flow stays inside the single WebView.
  Opening the app never launches Chrome or any external browser/app.
- `window.open` is intercepted with a JS bridge that routes the URL back into the
  main WebView, so no second WebView is created for popups and OAuth popup flows
  stay in-app. `<a target="_blank">` links fall back to a throwaway WebView that
  is destroyed 300 ms after its URL is read.
- **Notifikasi gabungan**: setiap halaman muse dipindai lewat JS bridge; tombol
  `Allow` / `Approve` / `Izinkan` / `Setujui` di dalam kartu request/notifikasi
  dicatat per akun. Tombol **Notif** di navigasi bawah membuka panel inbox untuk
  semua akun: kartu permintaan bisa diketuk untuk membuka akun terkait.
  **Setujui semua** menjalankan satu klik persetujuan di tiap akun secara
  berurutan (satu WebView, sesi cookie diganti lalu dikembalikan), dan
  **Cek semua akun** memindai halaman notifikasi tiap akun.
- **Grup chat**: tombol **Grup** membuka satu percakapan untuk semua akun.
  Pesan dikirim ke akun yang disebut (`@akun1`, `@akun2`, ...) atau ke semua
  peserta bila tanpa mention. Tiap akun dijalankan berurutan di WebView yang
  sama (kirim → tunggu balasan → kumpulkan), lalu semua balasan tampil sebagai
  bubble chat (kiri untuk akun, kanan untuk pesan kita). Pilihan peserta diatur
  lewat chip **Peserta** di atas percakapan.
- **Pusat unduhan**: tombol **Unduh** membuka panel berisi foto/video yang
  dikirim di semua akun muse. **Scan akun** memindai tiap akun berurutan lewat
  WebView yang sama (cookie akun dipasang, halaman dimuat, media dikumpulkan),
  lalu daftar disimpan per akun. Ada chip filter **Semua / @akun1 / @akun2 ...**,
  tiap baris punya checkbox untuk memilih beberapa media, tombol **Download
  dipilih (n)** untuk yang dicentang, **Download semua (n)** untuk seluruh media
  di filter aktif, dan **Halaman ini** untuk memilih media di halaman yang
  sedang terbuka. Tekan lama foto/video di halaman juga langsung menawarkan
  unduhan. Media `http(s)` diunduh di antrean satu worker memakai cookie akun
  pemiliknya; `blob:`/`data:` dibaca halaman lalu dikirim per chunk. Semua hasil
  masuk ke galeri bersama: `Pictures/Muse`, `Movies/Muse`, atau `Downloads/Muse`
  lewat MediaStore (tanpa izin penyimpanan tambahan).
- **Auto-update**: on launch the app asks
  `api.github.com/repos/famgua-gif/Muse-multidesk-mobile/releases/latest` for the
  newest release and compares its tag with the installed `versionName`. When a
  newer tag is published, an update banner appears below the top bar; **Unduh**
  downloads the release APK, then hands it to the system installer through
  `ApkProvider` (`content://id.muse.multidesk.apk/update.apk`). Android asks once
  for "install unknown apps" permission. No manual reinstall after this version.

## Releases

Push to `main` → CI builds → if `versionName` in `app/build.gradle` has no
release yet, CI tags `v<version>` and publishes the APK as a GitHub release
automatically. Installed copies then see it via the in-app updater. Bump
`versionName` (and `versionCode`) to ship an update.

## Build requirements

- 32-bit and 64-bit: the APK contains **no native libraries at all**. It installs
  and runs on `armeabi-v7a` (Redmi 9C / Helio G35, Android 10) and on
  `arm64-v8a` from the same file. Nothing is arm64-only.
- `minSdk 29`, `targetSdk 34`, `compileSdk 34`.
- No AndroidX, no Kotlin, no third-party dependencies. Framework classes only.
- Release build runs R8 with resource shrinking, so the APK stays small.

## Performance notes

- `web.pauseTimers()` on pause — the renderer stops animating in the background.
- `setMediaPlaybackRequiresUserGesture(true)` — autoplay is the main frame-drop
  source on low-end SoCs.
- `largeHeap=false` — keeps the process inside the 32-bit heap budget instead of
  letting GC churn.
- Cache cleared only on `TRIM_MEMORY_RUNNING_LOW`.
- No `evaluateJavascript` polling; localStorage is only read when switching or
  deleting an account.

## Build locally

```bash
gradle wrapper --gradle-version 8.7
./gradlew :app:assembleRelease
```

Output: `app/build/outputs/apk/release/app-release.apk`.

CI builds it too — every push to `main` uploads the APK as an artifact, and a
`v*` tag publishes a GitHub release with the APK attached.

## Signing

Release builds are signed with the fixed key in `app/muse-release.keystore`
(alias `muse`), so every CI build has the same signature and future updates
install over the previous version. `v1.2.0` and later use this key: the older
`v1.0.0` / `v1.1.0` builds were signed with the throwaway debug key, so uninstall
the old app once before installing `v1.2.0` or newer. After that, in-app updates
work normally and Play Protect no longer sees a debug-signed APK.
