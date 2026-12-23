// Kafi IPTV — Admin panel logic.
//
// Uses the Firebase JS SDK v10 (modular) from the CDN. The UI hides the panel
// for non-admin emails, but the REAL gate is firestore.rules: a signed-in user
// whose token email is in the admin allowlist is the only one the server will
// let read/write the accounts collection. Nothing here is trusted on its own.

import { initializeApp } from "https://www.gstatic.com/firebasejs/10.12.2/firebase-app.js";
import {
  getAuth,
  onAuthStateChanged,
  signInWithEmailAndPassword,
  signOut,
} from "https://www.gstatic.com/firebasejs/10.12.2/firebase-auth.js";
import {
  getFirestore,
  collection,
  getDocs,
  getDoc,
  doc,
  updateDoc,
  setDoc,
  deleteField,
  query,
  orderBy,
  serverTimestamp,
} from "https://www.gstatic.com/firebasejs/10.12.2/firebase-firestore.js";

import { firebaseConfig, ADMIN_EMAILS } from "./firebase-config.js";

const TIERS = ["GUEST", "PENDING", "APPROVED", "SUSPENDED"];

// ---------------------------------------------------------------------------
// Boot
// ---------------------------------------------------------------------------
let app, auth, db;
let allAccounts = [];       // cached account docs
let unsubAuth = null;

try {
  app = initializeApp(firebaseConfig);
  auth = getAuth(app);
  db = getFirestore(app);
} catch (e) {
  showLogin("info",
    "Firebase config is incomplete. Add the Web app id to admin/firebase-config.js.");
}

const $ = (id) => document.getElementById(id);

// ---------------------------------------------------------------------------
// DOM refs
// ---------------------------------------------------------------------------
const loginView = $("login-view");
const appView = $("app-view");
const loginForm = $("login-form");
const loginEmail = $("login-email");
const loginPassword = $("login-password");
const loginBtn = $("login-btn");
const dashError = $("dash-error");

// ---------------------------------------------------------------------------
// Auth flow
// ---------------------------------------------------------------------------
if (auth) {
  unsubAuth = onAuthStateChanged(auth, (user) => {
    if (user && isAdmin(user.email)) {
      showApp(user);
      loadAccounts();
      loadAppConfig();
    } else if (user) {
      // Signed in but not an admin — reject immediately.
      signOut(auth);
      showLogin("error", "This account is not an admin.");
    } else {
      showLogin();
    }
  });
}

loginForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  clearLogin();
  if (!auth) {
    showLogin("info", "Firebase isn't configured. Fill in admin/firebase-config.js first.");
    return;
  }
  loginBtn.disabled = true;
  loginBtn.textContent = "Signing in…";
  try {
    await signInWithEmailAndPassword(auth, loginEmail.value.trim(), loginPassword.value);
    // onAuthStateChanged takes it from here.
  } catch (err) {
    showLogin("error", authError(err));
  } finally {
    loginBtn.disabled = false;
    loginBtn.textContent = "Sign in";
  }
});

$("logout-btn").addEventListener("click", () => auth && signOut(auth));

function isAdmin(email) {
  if (!email) return false;
  return ADMIN_EMAILS.map((s) => s.toLowerCase()).includes(email.toLowerCase());
}

function authError(err) {
  const code = err && err.code ? err.code : "";
  switch (code) {
    case "auth/invalid-email": return "That email address is not valid.";
    case "auth/user-not-found":
    case "auth/wrong-password":
    case "auth/invalid-credential": return "Wrong email or password.";
    case "auth/too-many-requests": return "Too many attempts. Try again later.";
    case "auth/operation-not-allowed":
      return "Email/password sign-in is disabled. Enable it in Firebase Console → Authentication.";
    default: return (err && err.message) || "Sign-in failed.";
  }
}

function showLogin(kind, msg) {
  if (unsubAuth === null && kind) { /* noop */ }
  loginView.classList.remove("hidden");
  appView.classList.add("hidden");
  document.body.classList.remove("drawer-open");
  clearLogin();
  if (kind && msg) {
    const el = kind === "error" ? $("login-error") : $("login-notice");
    el.textContent = msg;
    el.classList.remove("hidden");
  }
}

function showApp(user) {
  loginView.classList.add("hidden");
  appView.classList.remove("hidden");
  $("who").textContent = user.email || "";
}

function clearLogin() {
  $("login-error").classList.add("hidden");
  $("login-notice").classList.add("hidden");
}

// ---------------------------------------------------------------------------
// Accounts
// ---------------------------------------------------------------------------
async function loadAccounts() {
  dashError.classList.add("hidden");
  try {
    const q = query(collection(db, "accounts"), orderBy("createdAt", "desc"));
    const snap = await getDocs(q);
    allAccounts = snap.docs.map((d) => ({ uid: d.id, ...d.data() }));
  } catch (e) {
    // Fall back to unordered read if the createdAt index isn't ready yet.
    try {
      const snap = await getDocs(collection(db, "accounts"));
      allAccounts = snap.docs.map((d) => ({ uid: d.id, ...d.data() }));
    } catch (e2) {
      dashError.textContent = firestoreError(e2);
      dashError.classList.remove("hidden");
      allAccounts = [];
    }
  }
  renderKpis();
  renderTable();
  renderRequests();
}

function renderRequests() {
  const panel = $("requests-panel");
  const list = $("requests-list");
  const reqs = [];
  for (const a of allAccounts) {
    const label = a.email || shortUid(a.uid);
    if (a.tier === "PENDING") {
      reqs.push({ uid: a.uid, label, kind: "account", title: "Account / cloud sync approval", at: a.createdAt });
    }
    if (a.testerRequestedAt && !a.testerAccess) {
      reqs.push({ uid: a.uid, label, kind: "tester", title: "Testing Center access", at: a.testerRequestedAt });
    }
    if (a.finderRequestedAt && !a.finderAccess) {
      reqs.push({ uid: a.uid, label, kind: "finder", title: "Stream Finder access", at: a.finderRequestedAt });
    }
  }
  if (reqs.length === 0) {
    panel.classList.add("hidden");
    list.innerHTML = "";
    $("requests-count").textContent = "";
    return;
  }
  panel.classList.remove("hidden");
  $("requests-count").textContent = `${reqs.length} pending`;
  list.innerHTML = "";
  for (const r of reqs) {
    const el = document.createElement("div");
    el.className = "request-item";
    el.innerHTML = `
      <div>
        <div class="who">${esc(r.label)}</div>
        <div class="meta">${esc(r.title)}${r.at ? " · " + esc(fmtDate(r.at)) : ""}</div>
      </div>
      <div class="request-actions"></div>
    `;
    const actions = el.querySelector(".request-actions");
    const approve = document.createElement("button");
    approve.className = "btn tiny ok";
    approve.textContent = "Approve";
    approve.addEventListener("click", () => decideRequest(r, true, approve));
    const deny = document.createElement("button");
    deny.className = "btn tiny danger";
    deny.textContent = "Deny";
    deny.addEventListener("click", () => decideRequest(r, false, deny));
    actions.append(approve, deny);
    list.appendChild(el);
  }
}

async function decideRequest(r, approve, btn) {
  if (btn) btn.disabled = true;
  try {
    const ref = doc(db, "accounts", r.uid);
    if (r.kind === "account") {
      const tier = approve ? "APPROVED" : "SUSPENDED";
      await updateDoc(ref, { tier, updatedAt: serverTimestamp() });
      const row = allAccounts.find((a) => a.uid === r.uid);
      if (row) row.tier = tier;
    } else {
      const field = r.kind === "tester" ? "testerAccess" : "finderAccess";
      const reqField = r.kind === "tester" ? "testerRequestedAt" : "finderRequestedAt";
      const patch = { [field]: approve, updatedAt: serverTimestamp() };
      patch[reqField] = deleteField();
      await updateDoc(ref, patch);
      const row = allAccounts.find((a) => a.uid === r.uid);
      if (row) {
        row[field] = approve;
        delete row[reqField];
      }
    }
    renderKpis();
    renderTable();
    renderRequests();
  } catch (e) {
    dashError.textContent = firestoreError(e);
    dashError.classList.remove("hidden");
    if (btn) btn.disabled = false;
  }
}

function renderKpis() {
  const count = (t) => allAccounts.filter((a) => a.tier === t).length;
  $("kpi-total").textContent = allAccounts.length;
  $("kpi-approved").textContent = count("APPROVED");
  $("kpi-pending").textContent = count("PENDING");
  $("kpi-suspended").textContent = count("SUSPENDED");
}

function filtered() {
  const term = $("search").value.trim().toLowerCase();
  const tier = $("tier-filter").value;
  return allAccounts.filter((a) => {
    if (tier && a.tier !== tier) return false;
    if (!term) return true;
    return (
      (a.email || "").toLowerCase().includes(term) ||
      (a.uid || "").toLowerCase().includes(term)
    );
  });
}

function renderTable() {
  const rows = filtered();
  const body = $("accounts-body");
  if (rows.length === 0) {
    body.innerHTML = `<tr><td colspan="5" class="empty">No accounts.</td></tr>`;
    return;
  }
  body.innerHTML = "";
  for (const a of rows) {
    const tr = document.createElement("tr");

    const tier = a.tier && TIERS.includes(a.tier) ? a.tier : "GUEST";
    const badges = [];
    if (a.tier === "PENDING") badges.push('<span class="badge">Approval</span>');
    if (a.testerRequestedAt && !a.testerAccess) badges.push('<span class="badge">Tester</span>');
    if (a.finderRequestedAt && !a.finderAccess) badges.push('<span class="badge">Finder</span>');
    tr.innerHTML = `
      <td>${esc(a.email || "(no email)")}${badges.join("")}</td>
      <td><span class="pill ${tier}">${tier}</span></td>
      <td class="muted small">${fmtDate(a.createdAt)}</td>
      <td class="uid">${esc(shortUid(a.uid))}</td>
      <td class="right"></td>
    `;

    const actions = tr.querySelector("td.right");

    const sel = document.createElement("select");
    sel.className = "tier-select";
    sel.innerHTML = TIERS.map(
      (t) => `<option value="${t}"${t === tier ? " selected" : ""}>${t}</option>`
    ).join("");
    sel.addEventListener("change", () => setTier(a.uid, sel.value, sel));
    actions.appendChild(sel);

    const details = document.createElement("button");
    details.className = "btn tiny ghost";
    details.textContent = "Details";
    details.style.marginLeft = "8px";
    details.addEventListener("click", () => openDrawer(a.uid));
    actions.appendChild(details);

    body.appendChild(tr);
  }
}

async function setTier(uid, tier, selectEl) {
  selectEl.disabled = true;
  try {
    await updateDoc(doc(db, "accounts", uid), {
      tier,
      updatedAt: serverTimestamp(),
    });
    const row = allAccounts.find((a) => a.uid === uid);
    if (row) row.tier = tier;
    renderKpis();
    renderTable();
  } catch (e) {
    dashError.textContent = firestoreError(e);
    dashError.classList.remove("hidden");
    selectEl.disabled = false;
  }
}

$("search").addEventListener("input", renderTable);
$("tier-filter").addEventListener("change", renderTable);
$("refresh-btn").addEventListener("click", loadAccounts);

// ---------------------------------------------------------------------------
// User details drawer
// ---------------------------------------------------------------------------
async function openDrawer(uid) {
  const acct = allAccounts.find((a) => a.uid === uid) || { uid };
  $("drawer-title").textContent = acct.email || uid;
  $("drawer-sub").textContent = "UID: " + uid;
  const body = $("drawer-body");
  body.textContent = "Loading…";
  $("drawer").classList.remove("hidden");
  $("drawer-backdrop").classList.remove("hidden");
  document.body.classList.add("drawer-open");

  const sections = [];

  // Playlists (users/{uid}/playlists)
  const playlists = await safeList(["users", uid, "playlists"]);
  sections.push(renderSection(
    `Playlists (${playlists.length})`,
    playlists, (p) => ({
      title: p.name || "(untitled playlist)",
      sub: [p.type, p.channelCount != null ? `${p.channelCount} channels` : null]
        .filter(Boolean).join(" · ") || (p.id || ""),
    })
  ));

  // Tests (users/{uid}/tests)
  const tests = await safeList(["users", uid, "tests"]);
  sections.push(renderSection(
    `Test history (${tests.length})`,
    tests, (t) => ({
      title: t.kind || t.type || "test",
      sub: [t.status, fmtDate(t.createdAt)].filter(Boolean).join(" · "),
    })
  ));

  sections.push(renderAccessSection(acct));

  body.innerHTML = sections.join("") || `<p class="muted">No data.</p>`;
  body.querySelectorAll("[data-access]").forEach((btn) => {
    btn.addEventListener("click", () => {
      setAccess(uid, btn.dataset.access, btn.dataset.on === "1", btn);
    });
  });
}

function renderAccessSection(acct) {
  const row = (label, field, reqField, kind) => {
    const on = acct[field] === true;
    const pending = acct[reqField] != null && !on;
    return `<div class="access-row">
      <span>${label}: <span class="pill ${on ? "APPROVED" : "GUEST"}">${on ? "Granted" : "Locked"}</span>${pending ? '<span class="badge">Requested</span>' : ""}</span>
      <button class="btn tiny ${on ? "danger" : "ok"}" data-access="${kind}" data-on="${on ? "0" : "1"}">${on ? "Revoke" : "Approve"}</button>
    </div>`;
  };
  return `<div class="drawer-section"><h3>Access</h3>
    ${row("Tester access", "testerAccess", "testerRequestedAt", "tester")}
    ${row("Finder access", "finderAccess", "finderRequestedAt", "finder")}
  </div>`;
}

async function setAccess(uid, kind, on, btn) {
  if (btn) btn.disabled = true;
  try {
    const field = kind === "tester" ? "testerAccess" : "finderAccess";
    const reqField = kind === "tester" ? "testerRequestedAt" : "finderRequestedAt";
    const patch = { [field]: on, updatedAt: serverTimestamp() };
    if (on) patch[reqField] = deleteField();
    await updateDoc(doc(db, "accounts", uid), patch);
    const row = allAccounts.find((a) => a.uid === uid);
    if (row) {
      row[field] = on;
      if (on) delete row[reqField];
    }
    renderKpis();
    renderTable();
    renderRequests();
    openDrawer(uid);
  } catch (e) {
    dashError.textContent = firestoreError(e);
    dashError.classList.remove("hidden");
    if (btn) btn.disabled = false;
  }
}

function renderSection(title, items, mapper) {
  if (!items.length) {
    return `<div class="drawer-section"><h3>${esc(title)}</h3>
      <p class="muted small">None.</p></div>`;
  }
  const inner = items.map((it) => {
    const m = mapper(it);
    return `<div class="list-item">${esc(m.title)}
      <div class="sub">${esc(m.sub)}</div></div>`;
  }).join("");
  return `<div class="drawer-section"><h3>${esc(title)}</h3>${inner}</div>`;
}

async function safeList(pathSegments) {
  try {
    const snap = await getDocs(collection(db, ...pathSegments));
    return snap.docs.map((d) => ({ id: d.id, ...d.data() }));
  } catch (e) {
    return [];
  }
}

function closeDrawer() {
  $("drawer").classList.add("hidden");
  $("drawer-backdrop").classList.add("hidden");
  document.body.classList.remove("drawer-open");
}
$("drawer-close").addEventListener("click", closeDrawer);
$("drawer-backdrop").addEventListener("click", closeDrawer);
document.addEventListener("keydown", (e) => { if (e.key === "Escape") closeDrawer(); });

// ---------------------------------------------------------------------------
// App update / force update (meta/app_config)
// ---------------------------------------------------------------------------
async function loadAppConfig() {
  const status = $("update-status");
  const msg = $("update-msg");
  msg.classList.add("hidden");
  try {
    const snap = await getDoc(doc(db, "meta", "app_config"));
    const c = snap.exists() ? snap.data() : {};
    $("upd-name").value = c.latestVersionName || "";
    $("upd-code").value = c.latestVersionCode != null ? String(c.latestVersionCode) : "";
    $("upd-min").value = c.minVersionCode != null ? String(c.minVersionCode) : "0";
    $("upd-url").value = c.updateUrl || "";
    $("upd-msg").value = c.message || "";
    $("upd-force").checked = c.forceUpdate !== false;
    status.textContent = snap.exists()
      ? `Published: ${c.latestVersionName || "?"} (code ${c.latestVersionCode ?? "?"})`
      : "No update published yet";
  } catch (e) {
    status.textContent = "";
    showUpdateMessage("error", firestoreError(e));
  }
}

function showUpdateMessage(kind, text) {
  const el = $("update-msg");
  el.className = `alert ${kind}`;
  el.textContent = text;
}

async function saveAppConfig() {
  const code = parseInt($("upd-code").value, 10);
  if (!Number.isFinite(code) || code < 1) {
    showUpdateMessage("error", "Latest version code must be a positive number (e.g. 5).");
    return;
  }
  const min = parseInt($("upd-min").value, 10);
  const btn = $("upd-save");
  btn.disabled = true;
  try {
    const name = $("upd-name").value.trim();
    await setDoc(doc(db, "meta", "app_config"), {
      latestVersionName: name,
      latestVersionCode: code,
      minVersionCode: Number.isFinite(min) && min > 0 ? min : 0,
      updateUrl: $("upd-url").value.trim(),
      forceUpdate: $("upd-force").checked,
      message: $("upd-msg").value.trim(),
      updatedAt: serverTimestamp(),
    }, { merge: true });
    await loadAppConfig();
    showUpdateMessage("ok", `Published ${name || "version"} (code ${code}). Older app builds will now be blocked.`);
  } catch (e) {
    showUpdateMessage("error", firestoreError(e));
  } finally {
    btn.disabled = false;
  }
}

$("upd-save").addEventListener("click", saveAppConfig);
$("upd-reload").addEventListener("click", loadAppConfig);

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------
function firestoreError(err) {
  const code = err && err.code ? err.code : "";
  if (code === "permission-denied") {
    return "Permission denied. Your email must be in the admin allowlist in firestore.rules.";
  }
  if (code === "failed-precondition") {
    return "This query needs an index. Create it from the Firebase Console link in the browser console.";
  }
  return (err && err.message) || "Firestore request failed.";
}

function esc(s) {
  return String(s == null ? "" : s)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
}

function shortUid(uid) {
  if (!uid) return "";
  return uid.length > 14 ? uid.slice(0, 8) + "…" + uid.slice(-4) : uid;
}

function fmtDate(v) {
  if (!v) return "—";
  let d;
  if (typeof v.toDate === "function") d = v.toDate();       // Firestore Timestamp
  else if (typeof v === "number") d = new Date(v);
  else if (typeof v === "string") d = new Date(v);
  else return "—";
  if (isNaN(d.getTime())) return "—";
  return d.toLocaleDateString(undefined, { year: "numeric", month: "short", day: "numeric" });
}
