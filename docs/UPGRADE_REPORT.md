# Kafi IPTV — upgrade report

Everything below was written blind (no local Android SDK/JDK). The only compile
check is CI (GitHub Actions). **Nothing here has been compiled yet** — push and
let Actions surface errors.

## Done (implemented, awaiting CI verification)

**Phase 0 — build & config**
- Firebase BOM 33.5.1 (auth, firestore), play-services-auth, coroutines-play-services.
- App Check artifacts (Play Integrity + Debug).
- Placeholder `app/google-services.json` (package matches `com.kafi.iptv`).
- CI: unit tests → lint (report-only) → assembleDebug → upload APK + lint report.

**Phase 1 — data & security**
- Room v2 with a real `MIGRATION_1_2` (no destructive migration).
- `PlaylistEntity.autoUpdateMode` + `isActive`; `ChannelEntity.contentType`.
- `CredentialVault` (Android Keystore AES/GCM) for passwords & MACs; legacy
  plaintext migration on first launch.

**Phase 2 — import & management**
- 5 formats: Xtream, MAC Portal (Stalker), JSON, M3U/M3U8, Index URL (+ local,
  custom).
- `XtreamClient`, `MacPortalClient`, `IndexPlaylistParser`, `JsonPlaylistParser`.
- Playlist edit/manage dialogs, active playlist, per-playlist auto-update, tier
  limits in the Add screen + FAB.

**Phase 3 — Testing Center**
- `NetworkDiagnostics` (real probes, error classification, redaction).
- 9 testers incl. Direct URL Tester (Media3 playback, fullscreen, tracks,
  buffering) and structured expiry/account info.
- Copy-to-clipboard reports + persisted history (`TestHistoryStore`).

**Phase 4 — auto-update & profile**
- `AutoUpdateWorker` + `AutoUpdateScheduler` (WorkManager, network-constrained,
  unique periodic job; 5-min cadence refreshed each 15-min tick — Android's
  minimum). On-open refresh; last-updated shown in the playlist screen.
- Profile scaffold + Settings entries.

**Phase 5 — Firebase**
- `AuthRepository` (anonymous, email/password, register, reset, link, Google)
  with graceful degradation.
- `FirestoreAccountProvider` (server-authoritative tiers + bootstrap doc).
- `PlaylistSyncRepository` (metadata backup; paginated pull). Provider
  credentials ARE mirrored to `users/{uid}/playlists` for APPROVED accounts only
  (plaintext in Firestore, readable by owner + admins; see rules note).
- `firestore.rules`, Cloud Functions source (`functions/`), App Check init.

**Phase 6 — tests/docs**
- JVM unit tests: AccountTier, AutoUpdateMode, M3uParser, StableIds, redaction.
- Setup docs (`docs/FIREBASE_SETUP.md`).

## Needs your action

1. **Package-name mismatch** — root `google-services.json` is for
   `com.kcode.kafi.dev.bd.app`, not `com.kafi.iptv`. Fix per
   `docs/FIREBASE_SETUP.md` §1, then replace `app/google-services.json`.
2. **Push & run Actions** — share any compile errors; edits were blind.
3. **Deploy** Firestore rules + functions (Blaze plan) for server-side approval.

## Not implemented / intentionally out of scope

- No Web Admin Panel / Admin Dashboard / separate admin project (per spec).
- Full two-way Firestore channel sync (only playlist metadata is synced — channel
  lists would be large and can contain provider URLs).
- Cloud Functions are provided as source only; deploying is your step.
