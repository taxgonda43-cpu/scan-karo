// Parse a purchase bill from OCR output: { text, lines:[{t,x,y,w,h}] }
import { validGSTIN, snapRate, r2 } from './gst.js';

const DIGIT_FIX = { O: '0', D: '0', Q: '0', I: '1', L: '1', S: '5', B: '8', Z: '2', G: '6', T: '7' };
const ALPHA_FIX = { '0': 'O', '1': 'I', '5': 'S', '8': 'B', '2': 'Z', '6': 'G' };
// GSTIN layout: 2 digits, 5 alpha, 4 digits, 1 alpha, 1 alnum, 'Z', 1 alnum
const LAYOUT = 'DDAAAAADDDDAXZX';

function fixGstin(s) {
  let o = '';
  for (let i = 0; i < 15; i++) {
    let c = s[i]; const k = LAYOUT[i];
    if (k === 'D' && DIGIT_FIX[c]) c = DIGIT_FIX[c];
    if (k === 'A' && ALPHA_FIX[c]) c = ALPHA_FIX[c];
    if (k === 'Z' && c === '2') c = 'Z';
    o += c;
  }
  return o;
}

export function findGSTINs(text) {
  const up = (text || '').toUpperCase().replace(/[^A-Z0-9\n ]/g, ' ');
  const found = [];
  // collapse single spaces inside tokens that OCR may split
  const variants = [up, up.replace(/(?<=[A-Z0-9]) (?=[A-Z0-9])/g, '')];
  for (const v of variants) {
    const tokens = v.match(/[A-Z0-9]{15,}/g) || [];
    for (const tok of tokens) {
      for (let i = 0; i + 15 <= tok.length; i++) {
        const g = fixGstin(tok.slice(i, i + 15));
        if (validGSTIN(g) && !found.includes(g)) found.push(g);
      }
    }
  }
  return found;
}

const AMT_RE = /(?:₹|RS\.?|INR)?\s*(\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+\.\d{1,2}|\d{2,9})(?![\d%])/gi;
export function amountsIn(s) {
  const out = [];
  let m;
  const str = String(s).replace(/(\d)\s+\.(\d)/g, '$1.$2');
  AMT_RE.lastIndex = 0;
  while ((m = AMT_RE.exec(str))) {
    const raw = m[1];
    const after = str.slice(m.index + m[0].length, m.index + m[0].length + 2);
    if (/^\s*%/.test(after)) continue;
    const v = parseFloat(raw.replace(/,/g, ''));
    if (isFinite(v)) out.push(v);
  }
  return out;
}

const MONTHS = { JAN: 1, FEB: 2, MAR: 3, APR: 4, MAY: 5, JUN: 6, JUL: 7, AUG: 8, SEP: 9, SEPT: 9, OCT: 10, NOV: 11, DEC: 12 };
function mkDate(d, m, y) {
  d = +d; m = +m; y = +y;
  if (y < 100) y += 2000;
  if (m < 1 || m > 12 || d < 1 || d > 31 || y < 2017 || y > 2099) return null;
  return `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`;
}
export function findDates(text) {
  const out = [];
  const t = (text || '').toUpperCase();
  let m;
  const re1 = /\b(\d{1,2})[\/\-.](\d{1,2})[\/\-.](\d{2,4})\b/g;
  while ((m = re1.exec(t))) { const d = mkDate(m[1], m[2], m[3]); if (d) out.push({ d, i: m.index }); }
  const re2 = /\b(\d{1,2})[\s\-\/.]*(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEPT?|OCT|NOV|DEC)[A-Z]*[\s\-\/.,]*(\d{2,4})\b/g;
  while ((m = re2.exec(t))) { const d = mkDate(m[1], MONTHS[m[2]], m[3]); if (d) out.push({ d, i: m.index }); }
  return out.sort((a, b) => a.i - b.i);
}

// Lines on the same visual row to the right of a label line
function rowAmounts(lines, idx) {
  const L = lines[idx];
  const cy = L.y + L.h / 2;
  const own = amountsIn(L.t.replace(/@\s*\d+(\.\d+)?\s*%?/g, ' '));
  const right = lines
    .filter((o, j) => j !== idx && Math.abs(o.y + o.h / 2 - cy) < Math.max(L.h, o.h) * 0.7 && o.x > L.x)
    .sort((a, b) => a.x - b.x)
    .flatMap((o) => amountsIn(o.t));
  return [...own, ...right];
}

export function parseBill(ocr, ownGstin = '') {
  const text = ocr?.text || '';
  let lines = (ocr?.lines || []).slice();
  if (!lines.length) lines = text.split('\n').map((t, i) => ({ t, x: 0, y: i * 20, w: 100, h: 18 }));
  const res = { gstin: '', gstins: [], billNo: '', date: '', total: 0, taxable: 0, cgst: 0, sgst: 0, igst: 0, rate: 0, name: '' };

  const own = (ownGstin || '').toUpperCase();
  res.gstins = findGSTINs(text);
  res.gstin = res.gstins.find((g) => g !== own) || '';

  // supplier name: first line in top area that looks like a name
  const top = lines.slice().sort((a, b) => a.y - b.y).slice(0, 8);
  const nm = top.find((l) => /[A-Za-z]{3,}/.test(l.t) && !/(tax\s*invoice|invoice|bill|gstin|original|duplicate|cash\s*memo|estimate|phone|mob|email|www)/i.test(l.t));
  if (nm) res.name = nm.t.trim().slice(0, 60);

  // bill number
  const noRe = /(?:invoice|inv|bill|memo)\s*(?:no|number|#|num)\.?\s*[:\-.]?\s*([A-Z0-9][A-Z0-9\/\-]{0,20})/i;
  for (let i = 0; i < lines.length && !res.billNo; i++) {
    const m = lines[i].t.match(noRe);
    if (m && /\d/.test(m[1])) res.billNo = m[1];
    else if (/(?:invoice|inv|bill)\s*(?:no|number|#)\.?\s*[:\-]?\s*$/i.test(lines[i].t)) {
      const L = lines[i]; const cy = L.y + L.h / 2;
      const nxt = lines.filter((o) => Math.abs(o.y + o.h / 2 - cy) < L.h * 0.7 && o.x > L.x).sort((a, b) => a.x - b.x)[0];
      if (nxt && /\d/.test(nxt.t)) res.billNo = nxt.t.trim().split(/\s+/)[0];
    }
  }

  // date: prefer one near "date"
  const dates = findDates(text);
  const di = text.toUpperCase().search(/DATE|DATED|DT\b/);
  if (dates.length) {
    res.date = (di >= 0 ? dates.slice().sort((a, b) => Math.abs(a.i - di) - Math.abs(b.i - di))[0] : dates[0]).d;
  }

  // taxes
  const take = (re) => {
    let best = 0, rate = 0;
    lines.forEach((l, i) => {
      if (!re.test(l.t)) return;
      const rm = l.t.match(/(\d{1,2}(?:\.\d+)?)\s*%/);
      const vals = rowAmounts(lines, i).filter((v) => !(rm && v === parseFloat(rm[1])));
      if (vals.length) { const v = vals[vals.length - 1]; if (v > best) { best = v; if (rm) rate = parseFloat(rm[1]); } }
    });
    return { v: best, rate };
  };
  const c = take(/\bC\s?GST\b/i), s = take(/\bS\s?GST\b|\bUTGST\b/i), ig = take(/\bI\s?GST\b/i);
  res.cgst = c.v; res.sgst = s.v || (c.v ? c.v : 0); res.igst = ig.v;
  if (ig.v && !c.v) { res.cgst = 0; res.sgst = 0; }

  // total
  const totRe = /(grand\s*total|net\s*(amount|payable|total)|total\s*(amount|amt|invoice|value|payable)|invoice\s*(value|total|amount)|amount\s*payable|\btotal\b)/i;
  const cand = [];
  lines.forEach((l, i) => {
    if (!totRe.test(l.t) || /sub\s*total|taxable|total\s*tax|total\s*qty|quantity|in\s*words/i.test(l.t)) return;
    const vals = rowAmounts(lines, i);
    if (vals.length) cand.push({ v: vals[vals.length - 1], strong: /grand|net|payable|invoice/i.test(l.t), y: l.y });
  });
  if (cand.length) {
    const strong = cand.filter((x) => x.strong);
    const pool = strong.length ? strong : cand;
    res.total = Math.max(...pool.map((x) => x.v));
  }

  const taxRe = /(taxable\s*(value|amount|amt)?|sub\s*total|assessable)/i;
  let tx = 0;
  lines.forEach((l, i) => { if (taxRe.test(l.t)) { const v = rowAmounts(lines, i); if (v.length) tx = Math.max(tx, v[v.length - 1]); } });
  res.taxable = tx;

  const tax = r2(res.cgst + res.sgst + res.igst);
  if (!res.total && res.taxable) res.total = Math.round(res.taxable + tax);
  if (!res.taxable && res.total && tax) res.taxable = r2(res.total - tax);
  if (res.taxable && tax) res.rate = snapRate((tax / res.taxable) * 100);
  else if (c.rate) res.rate = snapRate(c.rate * 2);
  else if (ig.rate) res.rate = snapRate(ig.rate);
  // sanity: taxes larger than taxable means misread
  if (res.taxable && tax > res.taxable) { res.cgst = res.sgst = res.igst = 0; res.rate = 0; }
  return res;
}
