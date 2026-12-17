# Muse Multidesk — Android

Multi-account Muse launcher for phones. Same idea as the desktop app: one window,
many accounts, each with its own `hatch_sess` cookie.

## What it does

- One WebView, one account at a time. Switching an account snapshots the cookie
  jar and localStorage into `SharedPreferences` and restores the target account's
  snapshot before the page loads. Only one renderer ever exists, so ten accounts
  cost the same memory as one.
- Connector logins never happen inside the WebView. A `facebook.com`,
  `instagram.com`, `threads.net`, `whatsapp.com`, `accounts.meta.com`,
  `accounts.google.com`, `appleid.apple.com` or `login.microsoftonline.com` URL
  is handed to the native app that owns the domain. If that app is not installed,
  the URL goes to a real browser (Chrome, Brave, Firefox, Edge, Samsung
  Internet), not to an embedded login page.
- `window.open` is intercepted with a JS bridge, so no second WebView is created
  for popups. `<a target="_blank">` links fall back to a throwaway WebView that
  is destroyed 300 ms after its URL is read.
- Returning from the native app reloads the page so the connector state shows up.
- **Auto-update**: on launch the app asks
  `api.github.com/repos/famgua-gif/Muse-multidesk-mobile/releases/latest` for the
  newest release and compares its tag with the installed `versionName`. When a
  newer tag is published, an **Update** button appears in the top bar; tapping it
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

The release build is signed with the auto-generated debug keystore so the APK is
directly installable. Android will show the usual "unknown developer" prompt on
first install.
