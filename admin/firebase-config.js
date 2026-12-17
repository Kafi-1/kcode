// Firebase web configuration for the Kafi IPTV admin panel.
//
// From Firebase Console → Project settings → General → Your apps → Web app (`</>`).
// If you haven't added a Web app yet, add one; Firebase then shows a `firebaseConfig`
// object — copy its `appId` (and verify the other fields) below.
export const firebaseConfig = {
  apiKey: "AIzaSyCLIndF9hpfEyOrDetg5Cd1Pf2YpCZNbPE",
  authDomain: "k-code-a715f.firebaseapp.com",
  projectId: "k-code-a715f",
  storageBucket: "k-code-a715f.firebasestorage.app",
  messagingSenderId: "871463061894",
  // REQUIRED — paste the Web app id, looks like: 1:871463061894:web:xxxxxxxxxxxx
  appId: "REPLACE_WITH_WEB_APP_ID"
};

// Admin allowlist — the email(s) allowed to sign in to this panel and manage users.
// IMPORTANT: this list is for the UI only. The real, server-side gate is
// firestore.rules — the SAME email must be listed there, or Firestore will deny.
export const ADMIN_EMAILS = ["REPLACE_WITH_ADMIN_EMAIL"];
