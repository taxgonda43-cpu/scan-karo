// Local-first store: everything in memory, persisted to IndexedDB.
// Each doc: { id, updatedAt, deleted?, ...fields }. Collections: parties, items, sales, purchases, payments, settings, billimg

const DB_NAME = 'hisaab';
const STORE = 'docs';
const mem = {}; // col -> Map(id -> doc)
const listeners = new Set();
let idb = null;
let changeHook = null; // called with (col, doc) for sync

function open() {
  return new Promise((res, rej) => {
    const r = indexedDB.open(DB_NAME, 1);
    r.onupgradeneeded = () => r.result.createObjectStore(STORE, { keyPath: 'key' });
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
}

export async function init() {
  idb = await open();
  const all = await new Promise((res, rej) => {
    const q = idb.transaction(STORE).objectStore(STORE).getAll();
    q.onsuccess = () => res(q.result); q.onerror = () => rej(q.error);
  });
  for (const row of all) col(row.col).set(row.doc.id, row.doc);
}

function col(name) { return mem[name] || (mem[name] = new Map()); }

function persist(colName, doc) {
  return new Promise((res) => {
    const tx = idb.transaction(STORE, 'readwrite');
    tx.objectStore(STORE).put({ key: colName + '__' + doc.id, col: colName, doc });
    tx.oncomplete = () => res(); tx.onerror = () => res();
  });
}

export const uid = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 8);

export function all(colName, includeDeleted = false) {
  const arr = [...col(colName).values()];
  return includeDeleted ? arr : arr.filter((d) => !d.deleted);
}
export function get(colName, id) {
  const d = col(colName).get(id);
  return d && !d.deleted ? d : null;
}

export async function put(colName, doc, { fromSync = false } = {}) {
  if (!doc.id) doc.id = uid();
  if (!fromSync) doc.updatedAt = Date.now();
  if (!doc.createdAt) doc.createdAt = doc.updatedAt || Date.now();
  col(colName).set(doc.id, doc);
  await persist(colName, doc);
  if (!fromSync && changeHook) changeHook(colName, doc);
  emit();
  return doc;
}

export async function remove(colName, id) {
  const d = col(colName).get(id);
  if (!d) return;
  // soft delete so the deletion can sync to other devices
  const tomb = { id, deleted: true, createdAt: d.createdAt };
  await put(colName, tomb);
}

export function allRaw() {
  const out = [];
  for (const [c, m] of Object.entries(mem)) for (const d of m.values()) out.push({ col: c, doc: d });
  return out;
}

export async function importRows(rows, { fromSync = false } = {}) {
  for (const { col: c, doc } of rows) {
    const cur = col(c).get(doc.id);
    if (fromSync && cur && (cur.updatedAt || 0) >= (doc.updatedAt || 0)) continue;
    col(c).set(doc.id, doc);
    await persist(c, doc);
  }
  emit();
}

export function onChange(fn) { listeners.add(fn); return () => listeners.delete(fn); }
let t = null;
function emit() { clearTimeout(t); t = setTimeout(() => listeners.forEach((f) => f()), 30); }
export function setChangeHook(fn) { changeHook = fn; }

// settings are a single doc
export function settings() { return get('settings', 'main') || { id: 'main' }; }
export async function saveSettings(s) { return put('settings', { ...settings(), ...s, id: 'main' }); }

// small key-value for device-only things (firebase config, sync cursors)
export const local = {
  get(k, def = null) { try { const v = localStorage.getItem('hk_' + k); return v == null ? def : JSON.parse(v); } catch { return def; } },
  set(k, v) { try { localStorage.setItem('hk_' + k, JSON.stringify(v)); } catch {} },
};

// Business home state (for CGST/SGST vs IGST)
export function homeState() { const s = settings(); return s.stateCode || (s.gstin || '').slice(0, 2) || '09'; }
