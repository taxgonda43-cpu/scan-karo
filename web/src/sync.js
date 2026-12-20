// Cloud sync with the user's own Firebase project (Firestore + Email login)
import { initializeApp, deleteApp } from 'firebase/app';
import { getAuth, signInWithEmailAndPassword, createUserWithEmailAndPassword, onAuthStateChanged, signOut } from 'firebase/auth';
import { getFirestore, collection, doc, writeBatch, query, where, orderBy, onSnapshot, serverTimestamp, Timestamp } from 'firebase/firestore';
import * as db from './db.js';

let app = null, auth = null, fs = null, user = null, unsub = null;
const dirty = new Map(); // key -> {col, doc}
let pushTimer = null;
export const status = { state: 'off', msg: 'Cloud sync band hai', last: db.local.get('lastSync', 0) };
const subs = new Set();
export const onStatus = (f) => { subs.add(f); return () => subs.delete(f); };
function set(state, msg) { status.state = state; status.msg = msg; subs.forEach((f) => f(status)); }

export function parseConfig(text) {
  text = (text || '').trim();
  if (!text) return null;
  // accept the JS snippet Firebase shows: const firebaseConfig = { apiKey: "..." ... };
  const m = text.match(/\{[\s\S]*\}/);
  if (!m) throw new Error('Config me { } nahi mila');
  let body = m[0];
  try { return JSON.parse(body); } catch {}
  body = body.replace(/([{,]\s*)([A-Za-z_][A-Za-z0-9_]*)\s*:/g, '$1"$2":').replace(/'/g, '"').replace(/,\s*}/g, '}');
  const cfg = JSON.parse(body);
  if (!cfg.apiKey || !cfg.projectId) throw new Error('apiKey / projectId missing');
  return cfg;
}

export async function start() {
  const cfg = db.local.get('fbConfig');
  db.setChangeHook((col, d) => { dirty.set(col + '__' + d.id, { col, doc: d }); schedulePush(); });
  // carry over unsynced changes made while offline / logged out
  for (const k of db.local.get('dirtyKeys', [])) {
    const [c, id] = k.split('__'); const d = db.all(c, true).find((x) => x.id === id);
    if (d) dirty.set(k, { col: c, doc: d });
  }
  if (!cfg) { set('off', 'Cloud sync band hai'); return; }
  try {
    if (app) { await deleteApp(app); app = null; }
    app = initializeApp(cfg);
    auth = getAuth(app);
    fs = getFirestore(app);
    onAuthStateChanged(auth, (u) => {
      user = u;
      if (u) { set('ok', 'Login: ' + u.email); listen(); schedulePush(0); }
      else { if (unsub) unsub(); unsub = null; set('login', 'Cloud login karein'); }
    });
  } catch (e) { set('error', 'Config galat: ' + e.message); }
}

export async function login(email, pass, create = false) {
  if (!auth) throw new Error('Pehle Firebase config save karein');
  try {
    if (create) await createUserWithEmailAndPassword(auth, email, pass);
    else await signInWithEmailAndPassword(auth, email, pass);
  } catch (e) {
    const c = e.code || '';
    if (c.includes('invalid-credential') || c.includes('wrong-password')) throw new Error('Email ya password galat');
    if (c.includes('email-already-in-use')) throw new Error('Ye email pehle se bana hai – Login dabayein');
    if (c.includes('weak-password')) throw new Error('Password kam se kam 6 akshar');
    if (c.includes('operation-not-allowed')) throw new Error('Firebase me Email/Password sign-in ON karein');
    throw new Error(e.message);
  }
  // first login on this device: push everything local
  for (const r of db.allRaw()) dirty.set(r.col + '__' + r.doc.id, r);
  schedulePush(0);
}
export async function logout() { if (auth) await signOut(auth); }

function schedulePush(ms = 1500) {
  db.local.set('dirtyKeys', [...dirty.keys()]);
  clearTimeout(pushTimer);
  pushTimer = setTimeout(push, ms);
}

const clean = (o) => JSON.parse(JSON.stringify(o));

async function push() {
  if (!user || !fs || !dirty.size) return;
  const items = [...dirty.values()];
  set('busy', 'Sync ho raha hai…');
  try {
    for (let i = 0; i < items.length; i += 400) {
      const batch = writeBatch(fs);
      for (const { col, doc: d } of items.slice(i, i + 400)) {
        batch.set(doc(fs, 'users', user.uid, 'docs', col + '__' + d.id), { col, id: d.id, updatedAt: d.updatedAt || Date.now(), serverAt: serverTimestamp(), data: clean(d) });
      }
      await batch.commit();
    }
    for (const it of items) { const k = it.col + '__' + it.doc.id; if (dirty.get(k) === it) dirty.delete(k); }
    db.local.set('dirtyKeys', [...dirty.keys()]);
    status.last = Date.now(); db.local.set('lastSync', status.last);
    set('ok', 'Synced ✓ ' + new Date().toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit' }));
  } catch (e) {
    set('error', 'Sync error: ' + (e.code === 'permission-denied' ? 'Firestore rules check karein' : e.message));
    pushTimer = setTimeout(push, 20000);
  }
}

function listen() {
  if (unsub) unsub();
  const since = db.local.get('pullCursor', 0);
  const q = query(collection(fs, 'users', user.uid, 'docs'), where('serverAt', '>', Timestamp.fromMillis(since)), orderBy('serverAt'));
  unsub = onSnapshot(q, async (snap) => {
    const rows = []; let max = since;
    snap.docChanges().forEach((ch) => {
      if (ch.type === 'removed') return;
      const v = ch.doc.data();
      if (v && v.data && v.col) { rows.push({ col: v.col, doc: v.data }); const t = v.serverAt?.toMillis?.() || 0; if (t > max) max = t; }
    });
    if (rows.length) {
      // don't overwrite local edits that are still waiting to be pushed
      const fresh = rows.filter((r) => { const k = r.col + '__' + r.doc.id; const d = dirty.get(k); return !d || (d.doc.updatedAt || 0) < (r.doc.updatedAt || 0); });
      await db.importRows(fresh, { fromSync: true });
      db.local.set('pullCursor', max);
    }
    if (!snap.metadata.hasPendingWrites) { status.last = Date.now(); db.local.set('lastSync', status.last); }
  }, (e) => set('error', 'Sync error: ' + (e.code === 'permission-denied' ? 'Firestore rules check karein' : e.message)));
}

export function syncNow() { if (user) { listen(); schedulePush(0); } }
export const isLoggedIn = () => !!user;
