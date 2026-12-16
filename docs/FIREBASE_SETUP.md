# Firebase setup (Kafi IPTV)

The app builds with a **placeholder** `app/google-services.json` so CI stays
green. Replace it with a real config before shipping.

## 1. Fix the package-name mismatch (IMPORTANT)

There is a real config at the repo root (`google-services.json`) whose
`package_name` is **`com.kcode.kafi.dev.bd.app`**. The app's `applicationId` is
**`com.kafi.iptv`**. The Google Services plugin fails if they differ
("No matching client found for package name …"). Choose ONE:

- **A. Add the app to Firebase** with package `com.kafi.iptv`, download the new
  `google-services.json`, and place it at `app/google-services.json`.
- **B. Change the app id** in `app/build.gradle.kts`
  (`namespace` + `applicationId`) to `com.kcode.kafi.dev.bd.app` and use the
  existing root config.

## 2. Enable products

In the Firebase console for your project:

- **Authentication** → enable **Anonymous** and **Email/Password**. Enable
  **Google** and add a Web client (needed for Google Sign-In).
- **Firestore** → create the database (production mode).
- **App Check** → register the Android app. For debug builds the app uses the
  Debug provider; register the debug token printed in Logcat. For release, Play
  Integrity must be enabled on the Play Console.

## 3. Deploy rules & functions

```bash
npm --prefix functions install
firebase deploy --only firestore:rules
firebase deploy --only functions        # requires the Blaze plan
```

## 4. Bootstrap an admin

Custom claims cannot be self-granted. Set the first admin once via CLI:

```bash
# Using the Admin SDK / gcloud, then toggle enforce in the app.
firebase functions:call setAdminClaim --data '{"uid":"<your-uid>"}'  # run as an existing admin
```

Initially grant the claim with `gcloud`/Admin SDK, then use `setAdminClaim`
for subsequent admins. `approveUser` (callable) then promotes users from
`PENDING` to `APPROVED`.

## Tier model

| Tier      | Max playlists | Set by                      |
|-----------|---------------|-----------------------------|
| GUEST     | 5             | client (anonymous sign-in)  |
| PENDING   | 5             | client (email/Google sign-in)|
| APPROVED  | unlimited     | **server only** (approveUser)|
| SUSPENDED | 0             | **server only**             |

Clients can read their own tier but can never raise it (see `firestore.rules`).
