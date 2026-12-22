# Kafi IPTV

A native Android IPTV player and M3U editor built with Kotlin and Jetpack Compose.

Load playlists from a local file, a remote M3U/JSON URL, or an Xtream Codes
account, then browse, search, edit, favorite and play channels with Media3
ExoPlayer.

## Features

- **Player** — Media3 (ExoPlayer) with HLS, DASH (.mpd), HTTP(S) and MPEG-TS support,
  per-channel User-Agent / Referer headers, optional software decoding, auto-reconnect
  (up to 3 attempts), auto-play / remember-last-channel toggles, retry on error,
  previous/next channel, favorite, copy link and share.
- **Playlist import** — local file (Storage Access Framework), M3U/M3U8 or JSON URL,
  Xtream Codes API, MAC Portal (Stalker), an index/directory URL, an empty custom
  playlist, or an `.m3u`/`.m3u8` file opened from another app (`ACTION_VIEW`
  auto-imports it). MAC portal streams are resolved lazily (create_link) at play
  time, so imports are fast and links never go stale.
- **Tolerant M3U parser** — handles `#EXTINF`, `#EXTGRP`, `#EXTVLCOPT`
  (`http-user-agent`, `http-referrer`) and unknown attributes, off the main thread.
- **M3U editor** — add / edit / duplicate / delete channels, multi-select with bulk
  delete, set category, hide/show, and export to M3U or JSON.
- **Refresh with stable IDs** — re-fetching a URL/Xtream playlist applies a diff
  (added / updated / removed) while preserving favorites and history via a stable
  channel identity (`tvg-id` → stream URL → name).
- **Favorites & recently watched** — stored by stable ID so they survive refreshes.
- **Global search** — debounced search across all channels.
- **EPG (best effort)** — import plain-text XMLTV from a URL (Settings → EPG).
- **Settings** — theme (System/Light/Dark, defaults to Dark), grid view, player
  options, clear history, clear image cache.
- **Image caching** — Coil, with a TV-icon / initial-letter fallback.

## Architecture

- **UI**: Jetpack Compose + Material 3, single-Activity with Navigation Compose.
- **Pattern**: MVVM. Each screen owns a `ViewModel` created with a
  `viewModelFactory { initializer { … } }`; state is exposed as `StateFlow` and
  collected with `collectAsStateWithLifecycle`.
- **DI**: manual `AppContainer` (no Hilt), created once in `KafiApp` and reached via
  `Context.appContainer()`.
- **Data**: Room (playlists, channels, favorites, watch history, EPG) + a
  `PlaylistRepository` that owns import/refresh/editor/export. Settings live in
  DataStore Preferences.
- **Networking**: OkHttp; `PlayerController` wires an `OkHttpDataSource` into ExoPlayer
  so per-channel headers apply.

```
app/src/main/java/com/kafi/iptv/
├── KafiApp.kt, MainActivity.kt
├── data/            local (Room), remote (OkHttp, Xtream), parser, export, prefs, model, repository
├── di/              AppContainer
├── player/          PlayerController (Media3 + OkHttp)
└── ui/              theme, navigation, components, home, playlists, editor, player, favorites, search, settings
```

## Building the APK (GitHub Actions)

This project is designed to be built in CI (no local Android SDK required).

1. Create a new GitHub repository and push the contents of this folder to it.
2. GitHub Actions runs automatically on push (see `.github/workflows/build.yml`).
   The workflow: sets up JDK 17 + the Android SDK, generates the Gradle wrapper
   (`gradle wrapper --gradle-version 8.9`), then runs `./gradlew assembleDebug`.
3. When the run finishes, download the **kafi-iptv-debug-apk** artifact from the run summary.

The built APK path inside the workspace is:

```
app/build/outputs/apk/debug/app-debug.apk
```

### Signed release build (optional)

The debug APK is built on every push. To also get a minified, signed release
APK, add these repository secrets (Settings → Secrets and variables → Actions):

- `RELEASE_KEYSTORE_BASE64` — base64 of your release JKS (`base64 -w0 release.jks`)
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

The workflow decodes the keystore to a temp file, runs `./gradlew assembleRelease`
and uploads the `kafi-iptv-release-apk` artifact. Release builds enable R8
minification + resource shrinking (`app/proguard-rules.pro`).

### Building locally (if you have the Android SDK)

```
gradle wrapper --gradle-version 8.9
./gradlew assembleDebug
```

## Signing & Firebase fingerprints (fixed — never changes)

Debug builds are signed with a **fixed keystore** committed at
`app/ci-debug.keystore` (alias `kafici`), wired up in `app/build.gradle.kts`
(`signingConfigs.ciDebug`). Because the key is committed to the repo, **every
future update of this app is signed with the same certificate**. The fingerprints
below are therefore stable and **must stay the same for all releases/updates**:

| Type | Fingerprint |
|------|-------------|
| **SHA-1** | `C1:A2:1F:F9:1F:9D:02:19:88:E9:8D:52:B6:04:13:8A:46:2C:8C:7D` |
| **SHA-256** | `3E:E4:79:AA:AC:4F:8F:E4:7C:0B:A2:C1:D9:85:F5:AD:4E:73:0E:00:43:62:9C:8F:35:73:F2:0D:43:13:E7:2D` |

> **Rule:** every new version / update of this app keeps the **same SHA-1 and
> SHA-256**. Register the SHA-1 above once in Firebase Console
> (Project settings → Your apps → Add fingerprint) and it never needs to change
> again. Do **not** regenerate or replace `app/ci-debug.keystore`.

The CI "Debug keystore fingerprints" step prints both values on every run so you
can confirm they still match. When the signing key first changed from the
random per-run debug key to this fixed one, install the new APK by **uninstalling
the old app first** (otherwise Android rejects the update with a signature
mismatch).

## Toolchain

Kotlin 2.0.21 · AGP 8.7.2 · Gradle 8.9 · KSP 2.0.21-1.0.28 ·
compileSdk/targetSdk 35 · minSdk 24 · JDK 17 · Media3 1.4.1 · Room 2.6.1 ·
Compose BOM 2024.10.01.

## Notes & limitations

- Channel details, sharing and the suggested-channels list are presented inside the
  **player screen** rather than a separate details page.
- EPG import handles plain-text XMLTV only; gzipped (`.xml.gz`) guides are not
  decompressed.
- Xtream live stream URLs are built as `…/live/<user>/<pass>/<id>.m3u8`; switch the
  extension to `.ts` in `XtreamClient` if your provider requires it.
- Credentials (Xtream password, portal MAC) live in the Android-Keystore-backed
  `CredentialVault` and are never logged. APPROVED accounts may sync playlist
  headers — credentials included, plaintext — to `users/{uid}` in Firestore for
  cloud backup; rules allow that data only for the owner and admins.
- Android auto-backup is disabled (`allowBackup="false"`, device-transfer rules
  in `res/xml/data_extraction_rules.xml` exclude the vault and local password
  hashes), so secrets never leave the device via Google backup.
- Cleartext HTTP is allowed because many IPTV/Stalker endpoints are HTTP-only and
  the URLs are user-supplied.
- Android TV / leanback is declared in the manifest; the touch UI is D-pad
  navigable but not separately optimized for TV.
- The first CI build is the real compile check — this project was authored without a
  local Android toolchain. If a build error appears in the Actions log, share it and
  it can be fixed iteratively.
