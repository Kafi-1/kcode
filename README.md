# Kafi IPTV

A native Android IPTV player and M3U editor built with Kotlin and Jetpack Compose.

Load playlists from a local file, a remote M3U/JSON URL, or an Xtream Codes
account, then browse, search, edit, favorite and play channels with Media3
ExoPlayer.

## Features

- **Player** — Media3 (ExoPlayer) with HLS, HTTP(S) and MPEG-TS support, per-channel
  User-Agent / Referer headers, retry on error, previous/next channel, favorite,
  copy link and share.
- **Playlist import** — local file (Storage Access Framework), M3U/M3U8 or JSON URL,
  Xtream Codes API, or an empty custom playlist.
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
3. When the run finishes, download the **app-debug** artifact from the run summary.

The built APK path inside the workspace is:

```
app/build/outputs/apk/debug/app-debug.apk
```

### Building locally (if you have the Android SDK)

```
gradle wrapper --gradle-version 8.9
./gradlew assembleDebug
```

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
- Credentials (Xtream username/password) are stored in the local Room database and
  are never logged.
- Android TV / leanback is declared in the manifest; the touch UI is D-pad
  navigable but not separately optimized for TV.
- The first CI build is the real compile check — this project was authored without a
  local Android toolchain. If a build error appears in the Actions log, share it and
  it can be fixed iteratively.
