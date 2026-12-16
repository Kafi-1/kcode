/**
 * Kafi IPTV — Cloud Functions (server-side trust).
 *
 * The client can never promote its own account tier; approval and tier changes
 * happen here, using the Admin SDK (which bypasses Firestore security rules).
 * Deploy requires the Blaze (pay-as-you-go) plan.
 */
const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { setGlobalOptions } = require("firebase-functions/v2");
const admin = require("firebase-admin");

admin.initializeApp();
setGlobalOptions({ region: "us-central1", maxInstances: 10 });

const TIERS = ["GUEST", "PENDING", "APPROVED", "SUSPENDED"];

// Server-side playlist limits (kept in sync with AccountTier.kt).
const MAX_PLAYLISTS = {
  GUEST: 5,
  PENDING: 5,
  APPROVED: Number.MAX_SAFE_INTEGER,
  SUSPENDED: 0,
};

/** Normalizes any account doc that appears without a valid tier. */
exports.onAccountCreated = onDocumentCreated("accounts/{uid}", async (event) => {
  const snap = event.data;
  if (!snap) return;
  const data = snap.data() || {};
  if (!TIERS.includes(data.tier)) {
    await snap.ref.set(
      { tier: "GUEST", createdAt: admin.firestore.FieldValue.serverTimestamp() },
      { merge: true }
    );
  }
});

/** Admin-only: approve / change a user's tier. */
exports.approveUser = onCall(async (request) => {
  if (!request.auth) {
    throw new HttpsError("unauthenticated", "Sign in required");
  }
  if (request.auth.token.admin !== true) {
    throw new HttpsError("permission-denied", "Admin only");
  }
  const { uid, tier } = request.data || {};
  if (!uid || !TIERS.includes(tier)) {
    throw new HttpsError("invalid-argument", "uid and a valid tier are required");
  }
  await admin.firestore().collection("accounts").doc(uid).set(
    { tier, updatedAt: admin.firestore.FieldValue.serverTimestamp() },
    { merge: true }
  );
  return { ok: true, uid, tier };
});

/** Admin-only: grant the admin custom claim to another user. */
exports.setAdminClaim = onCall(async (request) => {
  if (!request.auth || request.auth.token.admin !== true) {
    throw new HttpsError("permission-denied", "Admin only");
  }
  const { uid } = request.data || {};
  if (!uid) {
    throw new HttpsError("invalid-argument", "uid is required");
  }
  await admin.auth().setCustomUserClaims(uid, { admin: true });
  return { ok: true, uid };
});

/** Returns the effective playlist limit for a tier (for clients that ask). */
exports.getLimits = onCall((request) => {
  const tier = (request.data && request.data.tier) || "GUEST";
  return { tier, maxPlaylists: MAX_PLAYLISTS[tier] ?? MAX_PLAYLISTS.GUEST };
});
