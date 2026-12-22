# Kafi IPTV — Web Admin Panel

A static HTML/CSS/JS panel (no build step) that signs in with Firebase Auth and
manages user **account tiers** (`GUEST` / `PENDING` / `APPROVED` / `SUSPENDED`)
plus a per-user view of playlists and tests.

- **Frontend:** `index.html` + `admin.css` + `admin.js` (Firebase JS SDK v10, CDN).
- **Config:** `firebase-config.js` (project keys + admin email allowlist).
- **Server-side gate:** `../firebase/firestore.rules` — the only real security.

## 1. Fill in the config (`firebase-config.js`)

Open `admin/firebase-config.js` and replace the two placeholders:

| Placeholder | Where to get it |
|---|---|
| `appId: "REPLACE_WITH_WEB_APP_ID"` | Firebase Console → Project settings → General → Your apps → **Add app → Web (`</>`)** → copy the `appId` (`1:871463061894:web:…`) |
| `ADMIN_EMAILS` | Already set to `me@kafi.dev.bd` (matches `isAdminEmail()` in the rules). Change both lists together if you switch admins. |

> The admin email must **also** be added to the `isAdminEmail()` allowlist in
> `firebase/firestore.rules`. If the two lists don't match, sign-in succeeds but
> every read/write is denied. They are intentionally separate: the JS list only
> hides the UI; the rules list is what the server enforces.

## 2. Enable sign-in + create the admin user

Firebase Console → **Authentication → Sign-in method**:

- Enable **Email/Password**.
- **Add user** (Users tab) with your admin email + a strong password.

## 3. Deploy the Firestore rules

Paste `firebase/firestore.rules` into Firebase Console → **Firestore Database →
Rules → Publish**, or with the CLI:

```bash
firebase deploy --only firestore:rules
```

## 4. Host the panel (GitHub Pages)

This repo is already pushed to GitHub. Enable Pages once:

**Settings → Pages → Build and deployment → Source: Deploy from a branch →
Branch: `main` / folder: `/` (root) → Save.**

The panel is then at:

```
https://kafi-1.github.io/kcode/admin/
```

## 5. Authorize the Pages domain

Firebase Console → **Authentication → Settings → Authorized domains → Add
domain** → `kafi-1.github.io`.

## 6. (If Google/App Check is on) unblock the web panel

App Check enforcement would reject the web panel (it sends no App Check token).
Either register a **Web app with reCAPTCHA** in App Check, or keep enforcement
off while testing. Email/password auth itself doesn't need App Check.

## What the panel does

- Lists every `accounts/{uid}` doc: email, tier, created date, UID.
- KPI tiles: total / approved / pending / suspended.
- Search by email or UID; filter by tier.
- Change a user's tier inline (writes `tier` + `updatedAt`) — this is how you
  **approve** (`APPROVED`) or **suspend** (`SUSPENDED`) an account.
- Per-user **Details** drawer: lists `users/{uid}/playlists` and
  `users/{uid}/tests`.

## Security notes

- No self-promotion: the app's own rules forbid a client changing its `tier`;
  only this panel (admin email) can. See `firestore.rules`.
- The `apps`/`apiKey` in `firebase-config.js` are **public by design** (they
  ship in every web app). Security comes from Auth + rules, never from hiding the
  key.
- `noindex,nofollow` is set so the panel isn't searchable.
